package mdm.collector;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.stream.Collectors;
import java.util.logging.Logger;

/**
 * One poll: read, diff, store, all in one transaction (DESIGN.md §2). Each poll writes only what
 * changed; what the last committed poll left in the database is kept in memory (ADR 0007).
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
    private Committed committed;

    /**
     * What the last committed poll left in the database: a cache of it, never ahead of it. Loaded
     * with each new connection, replaced only after a commit, reloaded when the database no longer
     * ends at the cached poll (tables emptied, or another writer), dropped with a failed poll.
     */
    private record Committed(Instant lastPollAt, Map<StatementKey, Reading> lastSnapshot,
                             Map<StatementKey, Long> statementIds) {
    }

    public Collector(Config config) {
        this.config = config;
        this.calculator = new DeltaCalculator(config.pollInterval().multipliedBy(MAX_INTERVAL_POLLS));
    }

    public void pollOnce() throws SQLException {
        try {
            Connection c = connection();
            Instant now = store.now(c);
            if (!Objects.equals(store.lastPollAt(c), committed.lastPollAt())) {
                committed = load(c); // the database changed under the cache
            }
            List<ObservedStatement> observed = reader.read(c, config.ignoredRoles());
            List<Reading> readings = observed.stream().map(ObservedStatement::reading).toList();
            Instant previousPollAt = committed.lastPollAt();
            Map<StatementKey, Reading> previous = committed.lastSnapshot();
            Map<StatementKey, Reading> current = readings.stream()
                    .collect(Collectors.toMap(Reading::key, Function.identity()));

            List<StatementDelta> deltas = calculator.diff(previousPollAt, now, previous, readings);

            long pollId = store.insertPoll(c, now, calculator.intervalStart(previousPollAt, now));
            Map<StatementKey, Long> ids = new HashMap<>(committed.statementIds());
            ids.putAll(store.insertStatements(c,
                    observed.stream().filter(o -> !ids.containsKey(o.reading().key())).toList(), now));
            store.insertDeltas(c, pollId, deltas, ids);
            store.saveSnapshotChanges(c,
                    readings.stream().filter(r -> !r.equals(previous.get(r.key()))).toList(),
                    previous.keySet().stream().filter(key -> !current.containsKey(key)).toList());
            store.deletePollsBefore(c, now.minus(RETENTION));
            c.commit();
            committed = new Committed(now, current, ids);
            log(previousPollAt, now, readings.size(), deltas);
        } catch (SQLException | RuntimeException e) {
            // Nothing of this poll is stored. A new connection next time, and the cache loaded with it,
            // also cover a dropped connection.
            closeQuietly();
            throw e;
        }
    }

    private Committed load(Connection c) throws SQLException {
        return new Committed(store.lastPollAt(c), store.lastSnapshot(c), store.statementIds(c));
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
            committed = load(connection);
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
        committed = null;
    }
}
