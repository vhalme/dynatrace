package mdm.collector;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.stream.Collectors;
import java.util.logging.Logger;

/**
 * One poll: read, diff, store, all in one transaction (DESIGN.md §2). The previous poll is read
 * from the database each time, and only what changed is written (ADR 0007).
 */
public final class Collector {

    private static final Logger LOG = Logger.getLogger(Collector.class.getName());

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
            Instant now = store.now(c);
            Instant previousPollAt = store.lastPollAt(c);
            Map<StatementKey, Reading> previous = store.lastSnapshot(c);
            List<ObservedStatement> observed = reader.read(c, config.ignoredRoles());
            List<Reading> readings = observed.stream().map(ObservedStatement::reading).toList();

            List<StatementDelta> deltas = calculator.diff(previousPollAt, now, previous, readings);

            long pollId = store.insertPoll(c, now, calculator.intervalStart(previousPollAt, now));
            Map<StatementKey, Long> ids = store.statementIds(c);
            ids.putAll(store.insertStatements(c,
                    observed.stream().filter(o -> !ids.containsKey(o.reading().key())).toList(), now));
            store.insertDeltas(c, pollId, deltas, ids);
            Set<StatementKey> current = readings.stream().map(Reading::key).collect(Collectors.toSet());
            store.saveSnapshotChanges(c,
                    readings.stream().filter(r -> !r.equals(previous.get(r.key()))).toList(),
                    previous.keySet().stream().filter(key -> !current.contains(key)).toList());
            store.deletePollsBefore(c, now.minus(RETENTION));
            c.commit();
            log(previousPollAt, now, readings.size(), deltas);
        } catch (SQLException | RuntimeException e) {
            // Nothing of this poll is stored. A new connection next time also covers a dropped one.
            closeQuietly();
            throw e;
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
            // Floats exactly, also as text. pgjdbc asks for this when it connects, but Supabase's pooler
            // drops the request: total time then reads back rounded from the last snapshot.
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET extra_float_digits = 3");
            }
            reader = StatStatementsReader.create(connection);
            connection.commit(); // a SET inside a transaction that rolls back would be undone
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
