package mdm.collector;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/** One poll: read, diff, store, all in one transaction (DESIGN.md §2). */
public final class Collector {

    private static final Logger LOG = Logger.getLogger(Collector.class.getName());

    /** Any constant, the same for every collector: only one of them may poll at a time. */
    private static final long POLL_LOCK_KEY = 0x6D646D_636F6CL; // "mdm col"
    private static final Duration RETENTION = Duration.ofDays(7);
    /** A gap longer than this many poll intervals means the collector was down: no deltas. */
    private static final int MAX_INTERVAL_POLLS = 10;

    private final Config config;
    private final DeltaCalculator calculator;
    private final MonitoringStore store = new MonitoringStore();
    private Connection connection;
    private StatStatementsReader reader;

    public Collector(Config config) {
        this.config = config;
        this.calculator = new DeltaCalculator(config.pollInterval().multipliedBy(MAX_INTERVAL_POLLS));
    }

    public void pollOnce() throws SQLException {
        try {
            Connection c = connection();
            if (!tryPollLock(c)) {
                c.rollback();
                LOG.info("Skipped: another collector is polling");
                return;
            }
            Instant now = store.now(c);
            List<ObservedStatement> observed = reader.read(c, config.ignoredRoles());
            List<Reading> readings = observed.stream().map(ObservedStatement::reading).toList();
            Instant previousPollAt = store.lastPollAt(c);

            List<StatementDelta> deltas = calculator.diff(previousPollAt, now, store.lastSnapshot(c), readings);

            long pollId = store.insertPoll(c, now, calculator.intervalStart(previousPollAt, now));
            Map<StatementKey, Long> ids = store.statementIds(c, observed, now);
            store.insertDeltas(c, pollId, deltas, ids);
            store.replaceLastSnapshot(c, readings);
            store.deletePollsBefore(c, now.minus(RETENTION));
            c.commit();
            log(previousPollAt, now, readings.size(), deltas);
        } catch (SQLException | RuntimeException e) {
            // Nothing of this poll is stored. A new connection next time also covers a dropped one.
            closeQuietly();
            throw e;
        }
    }

    /** Transaction-scoped advisory lock: released by the commit or rollback, also if the collector dies. */
    private static boolean tryPollLock(Connection c) throws SQLException {
        try (Statement statement = c.createStatement();
             ResultSet rs = statement.executeQuery("SELECT pg_try_advisory_xact_lock(" + POLL_LOCK_KEY + ")")) {
            rs.next();
            return rs.getBoolean(1);
        }
    }

    private void log(Instant previousPollAt, Instant now, int statements, List<StatementDelta> deltas) {
        if (calculator.intervalStart(previousPollAt, now) == null) {
            LOG.info(() -> (previousPollAt == null ? "First poll" : "First poll after a gap since " + previousPollAt)
                    + ": " + statements + " statements read, no deltas stored");
            return;
        }
        long restarted = deltas.stream().filter(StatementDelta::countersRestarted).count();
        LOG.info(() -> "Poll: " + statements + " statements, " + deltas.size() + " with activity"
                + (restarted > 0 ? ", " + restarted + " with restarted counters" : ""));
    }

    /** One connection, kept between polls; opened again after a failed poll. */
    private Connection connection() throws SQLException {
        if (connection == null) {
            connection = DriverManager.getConnection(config.jdbcUrl(), config.connectionProperties());
            connection.setAutoCommit(false);
            reader = StatStatementsReader.create(connection);
            connection.commit();
        }
        return connection;
    }

    private void closeQuietly() {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException e) {
            LOG.log(Level.FINE, "Close failed", e);
        }
        connection = null;
    }
}
