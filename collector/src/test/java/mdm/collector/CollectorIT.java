package mdm.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The collector against a real PostgreSQL 17 with pg_stat_statements, set up with the repo's own
 * db/collector-role.sql and db/monitoring.sql. Covers what only a real database shows: exact call
 * counts, a real reset, own queries left out, and pg_stat_statements' own visibility rules.
 */
@Testcontainers
class CollectorIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17")
            .withCommand("postgres", "-c", "shared_preload_libraries=pg_stat_statements");

    private static final String UI_ROLE = "ui_reader";

    private Collector collector;

    @BeforeAll
    static void createSchema() throws Exception {
        try (Connection admin = admin(); Statement statement = admin.createStatement()) {
            statement.execute("CREATE EXTENSION pg_stat_statements");
            statement.execute(Files.readString(Path.of("../db/collector-role.sql")).replace("CHANGE-ME", "collector"));
            statement.execute(Files.readString(Path.of("../db/monitoring.sql")));
            statement.execute("CREATE ROLE " + UI_ROLE + " LOGIN PASSWORD 'ui'");
            statement.execute("CREATE TABLE items (id int PRIMARY KEY, name text)");
            statement.execute("INSERT INTO items SELECT g, 'item ' || g FROM generate_series(1, 1000) g");
            statement.execute("GRANT SELECT ON items TO " + UI_ROLE);
            statement.execute("GRANT USAGE ON SCHEMA monitoring TO " + UI_ROLE);
            statement.execute("GRANT SELECT ON monitoring.last_snapshot TO " + UI_ROLE);
        }
    }

    @BeforeEach
    void freshState() throws SQLException {
        try (Connection admin = admin(); Statement statement = admin.createStatement()) {
            statement.execute("TRUNCATE monitoring.statement_delta, monitoring.poll, monitoring.statement, monitoring.last_snapshot");
            statement.execute("SELECT pg_stat_statements_reset()");
        }
        collector = new Collector(Config.fromDatabaseUrl(collectorUrl(), Duration.ofSeconds(15), List.of(UI_ROLE)));
    }

    @Test
    void firstPollStoresNoDeltas_thenEachIntervalHasTheExactCalls() throws Exception {
        run("SELECT name AS probe_exact FROM items WHERE id = ?", 4);
        collector.pollOnce();
        assertEquals(0, callsOf("probe_exact"), "the first poll only stores the last snapshot");

        run("SELECT name AS probe_exact FROM items WHERE id = ?", 7);
        collector.pollOnce();
        run("SELECT name AS probe_exact FROM items WHERE id = ?", 3);
        collector.pollOnce();

        assertEquals(10, callsOf("probe_exact"));
        assertEquals(List.of(7L, 3L), callsPerPoll("probe_exact"));
    }

    @Test
    void realReset_thenMoreCallsThanBefore_storesTheTrueCountFlagged() throws Exception {
        run("SELECT name AS probe_reset FROM items WHERE id = ?", 5);
        collector.pollOnce();

        adminExecute("SELECT pg_stat_statements_reset()");
        run("SELECT name AS probe_reset FROM items WHERE id = ?", 8);
        collector.pollOnce();

        // "current - previous" would store 8 - 5 = 3.
        assertEquals(8, callsOf("probe_reset"));
        assertTrue(restartedFlag("probe_reset"));
    }

    @Test
    void ownQueries_ignoredRoles_andPasswords_neverReachMonitoring() throws Exception {
        collector.pollOnce();
        try (Connection ui = DriverManager.getConnection(POSTGRES.getJdbcUrl(), UI_ROLE, "ui");
             PreparedStatement statement = ui.prepareStatement("SELECT name AS probe_ui FROM items WHERE id = 1")) {
            statement.executeQuery().close();
        }
        adminExecute("CREATE ROLE someone LOGIN PASSWORD 'secret-in-ddl'");
        run("SELECT name AS probe_shop FROM items WHERE id = ?", 2);
        collector.pollOnce();
        collector.pollOnce();

        assertEquals(2, callsOf("probe_shop"), "the shop's query is collected");
        assertEquals(0, count("SELECT count(*) FROM monitoring.statement WHERE role_name = 'mdm_collector'"), "own role");
        assertEquals(0, count("SELECT count(*) FROM monitoring.statement WHERE role_name = '" + UI_ROLE + "'"), "ignored role");
        assertEquals(0, count("SELECT count(*) FROM monitoring.statement WHERE query LIKE '%secret-in-ddl%'"));
    }

    @Test
    void newStatementWhoseFirstRunSpansAPoll_isCounted() throws Exception {
        collector.pollOnce();
        // pg_stat_statements shows a statement only after its first execution finishes, with
        // stats_since at its start: before the poll that follows, yet it was not in the last snapshot.
        CompletableFuture<Void> slow = CompletableFuture.runAsync(() -> adminExecuteUnchecked("SELECT pg_sleep(2) AS probe_span"));
        waitUntilRunning("probe_span");
        collector.pollOnce();
        slow.get(10, TimeUnit.SECONDS);
        collector.pollOnce();

        assertEquals(1, callsOf("probe_span"));
        // The case this test is about: the statement was created before the poll that ran during it.
        assertEquals(1, count("SELECT count(*) FROM monitoring.last_snapshot ls"
                + " JOIN monitoring.statement s USING (userid, dbid, queryid, toplevel)"
                + " WHERE s.query LIKE '%probe_span%'"
                + " AND ls.stats_since < (SELECT polled_at FROM monitoring.poll ORDER BY id OFFSET 1 LIMIT 1)"));
    }

    @Test
    void idleStatements_overManyPolls_areNeverCountedAgain_behindAPoolerThatRoundsFloats() throws Exception {
        // Supabase's pooler drops pgjdbc's float setting: the session prints floats rounded to 15
        // digits (extra_float_digits 0), while results switch to exact binary after five executions
        // of the reader's query. An idle statement whose total rounds up then looked as if its total
        // time went down.
        Collector behindPooler = new Collector(behindPoolerConfig());
        // Whether a total rounds up at 15 digits is chance: add statements until one does.
        for (int i = 0; roundedTotals("probe_idle", ">") == 0; i += 10) {
            assertTrue(i < 400, "setup: no total printed rounded up");
            runDistinctStatements("probe_idle", i, 10);
        }

        for (int poll = 0; poll < 8; poll++) {
            behindPooler.pollOnce();
        }

        assertEquals(0, callsOf("probe_idle"), "they ran before the first poll and never again");
        assertEquals(0, count("SELECT count(*) FROM monitoring.statement_delta WHERE counters_restarted"));
    }

    @Test
    void lastSnapshotHoldsExactTotals_behindAPoolerThatRoundsFloats() throws Exception {
        // On its first polls the reader still gets text; the collector's own extra_float_digits = 3
        // keeps those values exact, so the stored snapshot is a true copy of what was read.
        runDistinctStatements("probe_exactness", 0, 20);
        assertTrue(roundedTotals("probe_exactness", "<>") > 0, "setup: some total must print rounded");

        new Collector(behindPoolerConfig()).pollOnce();

        assertEquals(0, count("SELECT count(*) FROM monitoring.last_snapshot l"
                + " JOIN pg_stat_statements s USING (userid, dbid, queryid, toplevel)"
                + " WHERE s.query LIKE '%probe_exactness%' AND l.total_exec_time_ms <> s.total_exec_time"));
    }

    @Test
    void restartedCollector_continuesFromTheStoredSnapshot_countingEachCallOnce() throws Exception {
        run("SELECT name AS probe_restart FROM items WHERE id = ?", 2);
        collector.pollOnce();
        run("SELECT name AS probe_restart FROM items WHERE id = ?", 5);

        new Collector(Config.fromDatabaseUrl(collectorUrl(), Duration.ofSeconds(15), List.of(UI_ROLE))).pollOnce();

        assertEquals(List.of(5L), callsPerPoll("probe_restart"));
    }

    @Test
    void storedSnapshot_equalsWhatWasRead_afterNewChangedIdleAndVanishedStatements() throws Exception {
        for (int i = 0; i < 4; i++) {
            run(snapshotProbe(i), 2);
        }
        collector.pollOnce();
        run(snapshotProbe(1), 3); // changed
        adminExecute("SELECT pg_stat_statements_reset(0, 0, queryid) FROM pg_stat_statements"
                + " WHERE query = 'SELECT name, id, id, id AS probe_snap FROM items WHERE id = $1'"); // probe 3 vanishes
        run(snapshotProbe(4), 1); // new
        collector.pollOnce();
        collector.pollOnce(); // probes 0 and 2 idle throughout

        assertEquals(0, count("""
                SELECT count(*) FROM
                  (SELECT userid, dbid, queryid, toplevel, calls, stats_since FROM pg_stat_statements
                   WHERE query LIKE '%probe_snap%') s
                FULL JOIN
                  (SELECT l.* FROM monitoring.last_snapshot l
                   JOIN monitoring.statement st USING (userid, dbid, queryid, toplevel)
                   WHERE st.query LIKE '%probe_snap%') l
                USING (userid, dbid, queryid, toplevel)
                WHERE s.calls IS DISTINCT FROM l.calls OR s.stats_since IS DISTINCT FROM l.stats_since"""));
        assertEquals(4, count("SELECT count(*) FROM monitoring.last_snapshot l JOIN monitoring.statement st"
                + " USING (userid, dbid, queryid, toplevel) WHERE st.query LIKE '%probe_snap%'"), "0, 1, 2 and 4");
    }

    @Test
    void idlePolls_writeNoSnapshotRows() throws Exception {
        run("SELECT name AS probe_quiet FROM items WHERE id = ?", 2);
        collector.pollOnce();
        collector.pollOnce();
        String before = snapshotRowVersions(); // read as the ignored role, so the read itself is not observed

        for (int poll = 0; poll < 3; poll++) {
            collector.pollOnce();
        }

        assertEquals(before, snapshotRowVersions(), "no snapshot row inserted, updated or deleted");
    }

    @Test
    void tablesEmptiedWhileRunning_nextPollStartsOverWithACompleteSnapshot() throws Exception {
        run("SELECT name AS probe_emptied FROM items WHERE id = ?", 2);
        collector.pollOnce();
        collector.pollOnce();

        // As DESIGN.md instructs for a change of ignored roles: the statements table is kept.
        adminExecute("TRUNCATE monitoring.statement_delta, monitoring.poll, monitoring.last_snapshot RESTART IDENTITY");
        collector.pollOnce();

        assertEquals(1, count("SELECT count(*) FROM monitoring.poll WHERE interval_start IS NULL"), "a first poll");
        assertEquals(0, count("SELECT count(*) FROM monitoring.statement_delta"));
        assertEquals(1, count("SELECT count(*) FROM monitoring.last_snapshot l JOIN monitoring.statement st"
                + " USING (userid, dbid, queryid, toplevel) WHERE st.query LIKE '%probe_emptied%'"),
                "the idle statement is in the snapshot again");

        run("SELECT name AS probe_emptied FROM items WHERE id = ?", 3);
        collector.pollOnce();
        assertEquals(List.of(3L), callsPerPoll("probe_emptied"));
    }

    @Test
    void droppedConnection_failsOnePoll_thenReconnects_withNothingLostOrCountedTwice() throws Exception {
        run("SELECT name AS probe_drop FROM items WHERE id = ?", 3);
        collector.pollOnce();
        run("SELECT name AS probe_drop FROM items WHERE id = ?", 4);
        collector.pollOnce();

        // Kill the collector's connection, as a pooler restart or a network drop would.
        adminExecute("SELECT pg_terminate_backend(pid, 5000) FROM pg_stat_activity WHERE usename = 'mdm_collector'");
        run("SELECT name AS probe_drop FROM items WHERE id = ?", 5);
        assertThrows(SQLException.class, collector::pollOnce, "the poll on the dead connection fails");
        collector.pollOnce();

        // The 5 calls land in the poll after the reconnect: none lost, none counted twice.
        assertEquals(List.of(4L, 5L), callsPerPoll("probe_drop"));
    }

    // --- helpers ---

    /** Distinct statements: a different column list each, so a different queryid (an alias alone is not). */
    private static String snapshotProbe(int i) {
        return "SELECT name" + ", id".repeat(i) + " AS probe_snap FROM items WHERE id = ?";
    }

    /** Each snapshot row's version (xmin), which changes when the row is written. */
    private static String snapshotRowVersions() throws SQLException {
        try (Connection ui = DriverManager.getConnection(POSTGRES.getJdbcUrl(), UI_ROLE, "ui");
             Statement statement = ui.createStatement();
             ResultSet rs = statement.executeQuery("SELECT string_agg(queryid || ':' || xmin, ',' ORDER BY queryid, userid)"
                     + " FROM monitoring.last_snapshot")) {
            rs.next();
            return rs.getString(1);
        }
    }

    /** The collector's connection as Supabase's pooler leaves it: floats printed with 15 digits. */
    private static Config behindPoolerConfig() {
        Config config = Config.fromDatabaseUrl(collectorUrl(), Duration.ofSeconds(15), List.of(UI_ROLE));
        config.connectionProperties().setProperty("options", "-c extra_float_digits=0");
        return config;
    }

    /**
     * Separate pg_stat_statements entries, each run three times. A different column list makes a
     * different statement; a different alias alone would not (it is not part of the queryid).
     */
    private static void runDistinctStatements(String marker, int from, int count) throws SQLException {
        for (int i = from; i < from + count; i++) {
            run("SELECT name" + ", id".repeat(i) + " AS " + marker + " FROM items WHERE id = ?", 3);
        }
    }

    /** How many of the marker's totals differ ({@code <>}) or round up ({@code >}) when printed with 15 digits. */
    private static long roundedTotals(String marker, String comparison) throws SQLException {
        Properties properties = new Properties();
        properties.setProperty("user", POSTGRES.getUsername());
        properties.setProperty("password", POSTGRES.getPassword());
        properties.setProperty("options", "-c extra_float_digits=0");
        try (Connection rounded = DriverManager.getConnection(POSTGRES.getJdbcUrl(), properties);
             Statement statement = rounded.createStatement();
             ResultSet rs = statement.executeQuery("SELECT count(*) FROM pg_stat_statements WHERE query LIKE '%"
                     + marker + "%' AND total_exec_time::text::float8 " + comparison + " total_exec_time")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static String collectorUrl() {
        return "postgresql://mdm_collector:collector@" + POSTGRES.getHost() + ":" + POSTGRES.getFirstMappedPort()
                + "/" + POSTGRES.getDatabaseName();
    }

    private static Connection admin() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    /** The shop's workload: one statement run {@code times} times as the admin role. */
    private static void run(String sql, int times) throws SQLException {
        try (Connection shop = admin(); PreparedStatement statement = shop.prepareStatement(sql)) {
            for (int i = 1; i <= times; i++) {
                statement.setInt(1, i);
                statement.executeQuery().close();
            }
        }
    }

    private static void adminExecute(String sql) throws SQLException {
        try (Connection admin = admin(); Statement statement = admin.createStatement()) {
            statement.execute(sql);
        }
    }

    private static void adminExecuteUnchecked(String sql) {
        try {
            adminExecute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Waits until the marker's statement is executing in another session. */
    private static void waitUntilRunning(String marker) throws Exception {
        for (int attempt = 0; attempt < 100; attempt++) {
            if (count("SELECT count(*) FROM pg_stat_activity WHERE state = 'active' AND pid <> pg_backend_pid()"
                    + " AND query LIKE '%" + marker + "%'") > 0) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError(marker + " never started");
    }

    private static long callsOf(String marker) throws SQLException {
        return count("SELECT coalesce(sum(d.calls), 0) FROM monitoring.statement_delta d"
                + " JOIN monitoring.statement s ON s.id = d.statement_id WHERE s.query LIKE '%" + marker + "%'");
    }

    private static List<Long> callsPerPoll(String marker) throws SQLException {
        try (Connection admin = admin(); Statement statement = admin.createStatement();
             ResultSet rs = statement.executeQuery("SELECT d.calls FROM monitoring.statement_delta d"
                     + " JOIN monitoring.statement s ON s.id = d.statement_id WHERE s.query LIKE '%" + marker + "%'"
                     + " ORDER BY d.poll_id")) {
            List<Long> calls = new java.util.ArrayList<>();
            while (rs.next()) {
                calls.add(rs.getLong(1));
            }
            return calls;
        }
    }

    private static boolean restartedFlag(String marker) throws SQLException {
        return count("SELECT count(*) FROM monitoring.statement_delta d JOIN monitoring.statement s ON s.id = d.statement_id"
                + " WHERE s.query LIKE '%" + marker + "%' AND d.counters_restarted") > 0;
    }

    private static long count(String sql) throws SQLException {
        try (Connection admin = admin(); Statement statement = admin.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
