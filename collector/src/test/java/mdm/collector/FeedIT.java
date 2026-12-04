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
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * monitoring.feed (DESIGN.md §5): what the page receives. The numbers the page shows are derived
 * in the browser and tested there (ui/src/derive.test.ts); here, that the right polls arrive.
 */
@Testcontainers
class FeedIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17")
            .withCommand("postgres", "-c", "shared_preload_libraries=pg_stat_statements");

    @BeforeAll
    static void createSchema() throws Exception {
        execute("CREATE EXTENSION pg_stat_statements");
        execute(Files.readString(Path.of("../db/collector-role.sql")).replace("CHANGE-ME", "collector"));
        execute(Files.readString(Path.of("../db/monitoring.sql")));
    }

    /** Statements 1 and 2; a first poll (a gap), then two 15-second polls; only statement 1 ran. */
    @BeforeEach
    void polls() throws SQLException {
        execute("TRUNCATE monitoring.statement_delta, monitoring.poll, monitoring.statement, monitoring.last_snapshot"
                + " RESTART IDENTITY");
        execute("""
                INSERT INTO monitoring.poll (polled_at, interval_start) VALUES
                  (now() - interval '45 s', NULL),
                  (now() - interval '30 s', now() - interval '45 s'),
                  (now() - interval '15 s', now() - interval '30 s');
                INSERT INTO monitoring.statement (userid, dbid, queryid, toplevel, role_name, query, first_seen_at)
                VALUES (10, 5, 1, true, 'shop', 'SELECT a', now()), (10, 5, 2, true, 'shop', 'SELECT b', now());
                INSERT INTO monitoring.statement_delta VALUES (2, 1, 4, 8.5, 6, 30, 10, false), (3, 1, 2, 3.0, 2, 5, 0, false);
                """);
    }

    @Test
    void firstLoad_returnsTheLastHour_withDeltasAsCompactRows() throws SQLException {
        assertEquals("[1, 2, 3]", text("SELECT jsonb_path_query_array(monitoring.feed(), '$.polls[*].id')"));
        assertEquals("[null, 15, 15]", text("SELECT jsonb_path_query_array(monitoring.feed(), '$.polls[*].interval_seconds')"),
                "a first poll has no interval");
        // [poll, statement, calls, total ms, rows, buffers = hit + read]
        assertEquals("[[2, 1, 4, 8.5, 6, 40], [3, 1, 2, 3, 2, 5]]", text("SELECT monitoring.feed() -> 'deltas'"));
        assertEquals("[{\"id\": 1, \"query\": \"SELECT a\", \"role_name\": \"shop\"}]", text("SELECT monitoring.feed() -> 'statements'"),
                "only statements the deltas refer to");
    }

    @Test
    void refresh_returnsOnlyPollsAfterTheCursor() throws SQLException {
        String cursor = "(SELECT polled_at FROM monitoring.poll WHERE id = 2)";

        assertEquals("[3]", text("SELECT jsonb_path_query_array(monitoring.feed(" + cursor + "), '$.polls[*].id')"));
        assertEquals("[[3, 1, 2, 3, 2, 5]]", text("SELECT monitoring.feed(" + cursor + ") -> 'deltas'"));
        assertEquals("[]", text("SELECT monitoring.feed((SELECT max(polled_at) FROM monitoring.poll)) -> 'polls'"),
                "nothing new: empty, not null");
    }

    @Test
    void cursorSurvivesTheJsonRoundTrip_exactly() throws SQLException {
        // The page passes back the polled_at string it received; it must select nothing older or equal.
        String cursor = "(monitoring.feed() -> 'polls' -> 1 ->> 'polled_at')::timestamptz";

        assertEquals("[3]", text("SELECT jsonb_path_query_array(monitoring.feed(" + cursor + "), '$.polls[*].id')"));
    }

    @Test
    void pollsOlderThanAnHour_areLeftOut_butLastPollAtStillSaysWhen() throws SQLException {
        execute("UPDATE monitoring.poll SET polled_at = polled_at - interval '2 hours',"
                + " interval_start = interval_start - interval '2 hours'");

        assertEquals("[]", text("SELECT monitoring.feed() -> 'polls'"));
        assertEquals("2", text("SELECT round(extract(epoch FROM (monitoring.feed() ->> 'now')::timestamptz"
                + " - (monitoring.feed() ->> 'last_poll_at')::timestamptz) / 3600)"), "the page can say: not reporting for 2 h");
    }

    @Test
    void noPollsAtAll_lastPollAtIsNull() throws SQLException {
        execute("TRUNCATE monitoring.poll CASCADE");

        assertNull(text("SELECT monitoring.feed() ->> 'last_poll_at'"));
    }

    // --- helpers ---

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static void execute(String sql) throws SQLException {
        try (Connection c = connect(); Statement statement = c.createStatement()) {
            statement.execute(sql);
        }
    }

    private static String text(String sql) throws SQLException {
        try (Connection c = connect(); Statement statement = c.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }
}
