package mdm.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The read functions in db/monitoring.sql (DESIGN.md §5), on hand-made polls and deltas: the
 * aggregation the page shows is where a plausible-looking wrong number is easiest to produce.
 */
@Testcontainers
class ReadFunctionsIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17")
            .withCommand("postgres", "-c", "shared_preload_libraries=pg_stat_statements");

    @BeforeAll
    static void createSchema() throws Exception {
        execute("CREATE EXTENSION pg_stat_statements");
        execute(Files.readString(Path.of("../db/collector-role.sql")).replace("CHANGE-ME", "collector"));
        execute(Files.readString(Path.of("../db/monitoring.sql")));
    }

    /** Two statements; a first poll, then three 15-second intervals ending 15 s ago. */
    @BeforeEach
    void polls() throws SQLException {
        execute("TRUNCATE monitoring.statement_delta, monitoring.poll, monitoring.statement, monitoring.last_snapshot"
                + " RESTART IDENTITY");
        execute("""
                INSERT INTO monitoring.poll (polled_at, interval_start) VALUES
                  (now() - interval '60 s', NULL),
                  (now() - interval '45 s', now() - interval '60 s'),
                  (now() - interval '30 s', now() - interval '45 s'),
                  (now() - interval '15 s', now() - interval '30 s');
                INSERT INTO monitoring.statement (userid, dbid, queryid, toplevel, role_name, query, first_seen_at)
                VALUES (10, 5, 1, true, 'shop', 'SELECT a', now()), (10, 5, 2, true, 'shop', 'SELECT b', now());
                """);
    }

    @Test
    void meanIsTotalOverCalls_notTheAverageOfIntervalMeans() throws SQLException {
        // One 100 ms call, then nine 1 ms calls. Average of the two interval means: 50.5 ms.
        insertDelta(2, 1, 1, 100.0);
        insertDelta(3, 1, 9, 9.0);

        assertEquals(10.9, single("SELECT mean_exec_time_ms FROM monitoring.top_queries(15) WHERE statement_id = 1"), 1e-9);
        assertEquals(10, single("SELECT calls FROM monitoring.top_queries(15) WHERE statement_id = 1"), 0);
    }

    @Test
    void shareOfTotal_addsUpToOne_overAllStatements() throws SQLException {
        insertDelta(2, 1, 1, 90.0);
        insertDelta(3, 2, 3, 10.0);

        assertEquals(0.9, single("SELECT share_of_total FROM monitoring.top_queries(15) WHERE statement_id = 1"), 1e-9);
        assertEquals(1.0, single("SELECT sum(share_of_total) FROM monitoring.top_queries(15)"), 1e-9);
    }

    @Test
    void window_countsOnlyIntervalsThatLieInsideIt() throws SQLException {
        // An interval that started 20 minutes ago is outside a 15-minute window, even though it ended inside.
        execute("INSERT INTO monitoring.poll (polled_at, interval_start) VALUES (now() - interval '14 min', now() - interval '20 min')");
        insertDelta(5, 1, 1000, 1000.0);
        insertDelta(2, 1, 4, 4.0);

        assertEquals(4, single("SELECT calls FROM monitoring.top_queries(15) WHERE statement_id = 1"), 0);
        assertEquals(1004, single("SELECT calls FROM monitoring.top_queries(30) WHERE statement_id = 1"), 0);
    }

    @Test
    void series_showsGapWhenNotCollecting_andZeroWhenNotCalled() throws SQLException {
        insertDelta(2, 1, 1, 100.0);
        insertDelta(3, 1, 9, 9.0);

        List<Long> calls = new ArrayList<>();
        List<Double> means = new ArrayList<>();
        try (Connection c = connect(); Statement statement = c.createStatement();
             ResultSet rs = statement.executeQuery("SELECT calls, mean_exec_time_ms FROM monitoring.query_series(1, 15)")) {
            while (rs.next()) {
                calls.add(rs.getObject(1) == null ? null : rs.getLong(1));
                means.add(rs.getObject(2) == null ? null : rs.getDouble(2));
            }
        }
        assertEquals(java.util.Arrays.asList(null, 1L, 9L, 0L), calls, "gap, 1, 9, then idle");
        assertEquals(java.util.Arrays.asList(null, 100.0, 1.0, null), means, "no mean without calls");
    }

    @Test
    void perCallColumns_rowsAndBuffersAreTheirOwnSums() throws SQLException {
        // 2 calls returning 5 rows, touching 30 blocks in memory and 10 read: buffers = hit + read.
        insertDelta(2, 1, 2, 4.0, 5, 30, 10);

        assertEquals(2.5, single("SELECT rows_per_call FROM monitoring.top_queries(15) WHERE statement_id = 1"), 1e-9);
        assertEquals(20.0, single("SELECT buffers_per_call FROM monitoring.top_queries(15) WHERE statement_id = 1"), 1e-9);
    }

    @Test
    void series_coversTheSameWindowAsTheTable() throws SQLException {
        // The same interval as in the window test: started 20 minutes ago, ended 14 minutes ago.
        execute("INSERT INTO monitoring.poll (polled_at, interval_start) VALUES (now() - interval '14 min', now() - interval '20 min')");
        insertDelta(5, 1, 1000, 1000.0);
        insertDelta(2, 1, 4, 4.0);

        assertEquals(single("SELECT calls FROM monitoring.top_queries(15) WHERE statement_id = 1"),
                single("SELECT sum(calls) FROM monitoring.query_series(1, 15)"), 0);
    }

    @Test
    void series_reportsEachIntervalsLength_soALongerOneIsNotABurst() throws SQLException {
        // A poll failed: the next one covers 30 s instead of 15.
        execute("INSERT INTO monitoring.poll (polled_at, interval_start) VALUES (now(), now() - interval '15 s' - interval '15 s')");
        insertDelta(5, 1, 20, 20.0);

        assertEquals(30, single("SELECT interval_seconds FROM monitoring.query_series(1, 15) WHERE calls = 20"), 0.001);
        assertEquals(15, single("SELECT interval_seconds FROM monitoring.query_series(1, 15) ORDER BY polled_at OFFSET 1 LIMIT 1"), 0.001);
        assertNull(object("SELECT interval_seconds FROM monitoring.query_series(1, 15) ORDER BY polled_at LIMIT 1"), "a gap has no interval");
    }

    @Test
    void collectorStatus_isMeasuredOnTheDatabaseClock() throws SQLException {
        assertEquals(15, single("SELECT seconds_since_last_poll FROM monitoring.collector_status()"), 1);
        execute("TRUNCATE monitoring.poll CASCADE");
        assertNull(object("SELECT last_poll_at FROM monitoring.collector_status()"));
    }

    // --- helpers ---

    private static void insertDelta(long pollId, long statementId, long calls, double totalMs) throws SQLException {
        insertDelta(pollId, statementId, calls, totalMs, calls, 10 * calls, 0);
    }

    private static void insertDelta(long pollId, long statementId, long calls, double totalMs,
                                    long rows, long blocksHit, long blocksRead) throws SQLException {
        execute("INSERT INTO monitoring.statement_delta VALUES (%d, %d, %d, %s, %d, %d, %d, false)"
                .formatted(pollId, statementId, calls, totalMs, rows, blocksHit, blocksRead));
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static void execute(String sql) throws SQLException {
        try (Connection c = connect(); Statement statement = c.createStatement()) {
            statement.execute(sql);
        }
    }

    private static double single(String sql) throws SQLException {
        return ((Number) object(sql)).doubleValue();
    }

    private static Object object(String sql) throws SQLException {
        try (Connection c = connect(); Statement statement = c.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getObject(1);
        }
    }
}
