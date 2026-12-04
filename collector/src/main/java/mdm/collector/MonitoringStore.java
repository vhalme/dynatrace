package mdm.collector;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/** Reads and writes the monitoring schema (db/monitoring.sql). Every method runs in the caller's transaction. */
public final class MonitoringStore {

    /** The database clock, so poll times never depend on the collector machine's clock. */
    public Instant now(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT now()")) {
            rs.next();
            return rs.getObject(1, OffsetDateTime.class).toInstant();
        }
    }

    /** When the previous poll ran; null if there was none. */
    public Instant lastPollAt(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT max(polled_at) FROM monitoring.poll")) {
            rs.next();
            OffsetDateTime last = rs.getObject(1, OffsetDateTime.class);
            return last == null ? null : last.toInstant();
        }
    }

    public Map<StatementKey, Reading> lastSnapshot(Connection connection) throws SQLException {
        Map<StatementKey, Reading> readings = new HashMap<>();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("""
                     SELECT userid, dbid, queryid, toplevel, stats_since,
                            calls, total_exec_time_ms, rows, shared_blks_hit, shared_blks_read
                     FROM monitoring.last_snapshot""")) {
            while (rs.next()) {
                StatementKey key = new StatementKey(rs.getLong("userid"), rs.getLong("dbid"), rs.getLong("queryid"),
                        rs.getBoolean("toplevel"));
                OffsetDateTime statsSince = rs.getObject("stats_since", OffsetDateTime.class);
                Counters counters = new Counters(rs.getLong("calls"), rs.getDouble("total_exec_time_ms"),
                        rs.getLong("rows"), rs.getLong("shared_blks_hit"), rs.getLong("shared_blks_read"));
                readings.put(key, new Reading(key, statsSince == null ? null : statsSince.toInstant(), counters));
            }
        }
        return readings;
    }

    /** @param intervalStart null when this poll stores no deltas */
    public long insertPoll(Connection connection, Instant polledAt, Instant intervalStart) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO monitoring.poll (polled_at, interval_start) VALUES (?, ?) RETURNING id")) {
            statement.setObject(1, utc(polledAt));
            if (intervalStart == null) {
                statement.setNull(2, Types.TIMESTAMP_WITH_TIMEZONE);
            } else {
                statement.setObject(2, utc(intervalStart));
            }
            try (ResultSet rs = statement.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** Adds the statements seen for the first time, and returns the id of every stored statement. */
    public Map<StatementKey, Long> statementIds(Connection connection, Collection<ObservedStatement> statements,
                                                Instant now) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO monitoring.statement (userid, dbid, queryid, toplevel, role_name, query, first_seen_at)
                VALUES (?::oid, ?::oid, ?, ?, ?, ?, ?)
                ON CONFLICT (userid, dbid, queryid, toplevel) DO NOTHING""")) {
            for (ObservedStatement statement : statements) {
                StatementKey key = statement.reading().key();
                insert.setLong(1, key.userId());
                insert.setLong(2, key.dbId());
                insert.setLong(3, key.queryId());
                insert.setBoolean(4, key.topLevel());
                insert.setString(5, statement.roleName());
                insert.setString(6, statement.query());
                insert.setObject(7, utc(now));
                insert.addBatch();
            }
            insert.executeBatch();
        }
        Map<StatementKey, Long> ids = new HashMap<>();
        try (Statement select = connection.createStatement();
             ResultSet rs = select.executeQuery("SELECT id, userid, dbid, queryid, toplevel FROM monitoring.statement")) {
            while (rs.next()) {
                ids.put(new StatementKey(rs.getLong("userid"), rs.getLong("dbid"), rs.getLong("queryid"),
                        rs.getBoolean("toplevel")), rs.getLong("id"));
            }
        }
        return ids;
    }

    public void insertDeltas(Connection connection, long pollId, Collection<StatementDelta> deltas,
                             Map<StatementKey, Long> statementIds) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO monitoring.statement_delta (poll_id, statement_id, calls, total_exec_time_ms, rows,
                                                        shared_blks_hit, shared_blks_read, counters_restarted)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")) {
            for (StatementDelta delta : deltas) {
                Counters counters = delta.delta();
                insert.setLong(1, pollId);
                insert.setLong(2, statementIds.get(delta.key()));
                insert.setLong(3, counters.calls());
                insert.setDouble(4, counters.totalExecTimeMs());
                insert.setLong(5, counters.rows());
                insert.setLong(6, counters.sharedBlksHit());
                insert.setLong(7, counters.sharedBlksRead());
                insert.setBoolean(8, delta.countersRestarted());
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    /** After this poll the last snapshot is exactly what was read: entries that disappeared drop out. */
    public void replaceLastSnapshot(Connection connection, Collection<Reading> readings) throws SQLException {
        try (Statement delete = connection.createStatement()) {
            delete.executeUpdate("DELETE FROM monitoring.last_snapshot");
        }
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO monitoring.last_snapshot (userid, dbid, queryid, toplevel, stats_since, calls,
                                                      total_exec_time_ms, rows, shared_blks_hit, shared_blks_read)
                VALUES (?::oid, ?::oid, ?, ?, ?, ?, ?, ?, ?, ?)""")) {
            for (Reading reading : readings) {
                StatementKey key = reading.key();
                Counters counters = reading.counters();
                insert.setLong(1, key.userId());
                insert.setLong(2, key.dbId());
                insert.setLong(3, key.queryId());
                insert.setBoolean(4, key.topLevel());
                if (reading.statsSince() == null) {
                    insert.setNull(5, Types.TIMESTAMP_WITH_TIMEZONE);
                } else {
                    insert.setObject(5, utc(reading.statsSince()));
                }
                insert.setLong(6, counters.calls());
                insert.setDouble(7, counters.totalExecTimeMs());
                insert.setLong(8, counters.rows());
                insert.setLong(9, counters.sharedBlksHit());
                insert.setLong(10, counters.sharedBlksRead());
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    /** Retention: older polls go, and their deltas with them (ON DELETE CASCADE). */
    public int deletePollsBefore(Connection connection, Instant cutoff) throws SQLException {
        try (PreparedStatement delete = connection.prepareStatement("DELETE FROM monitoring.poll WHERE polled_at < ?")) {
            delete.setObject(1, utc(cutoff));
            return delete.executeUpdate();
        }
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
