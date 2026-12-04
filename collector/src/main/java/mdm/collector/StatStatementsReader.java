package mdm.collector;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/** Reads the current counters from pg_stat_statements: the one query the collector runs against it. */
public final class StatStatementsReader {

    private final String sql;

    private StatStatementsReader(String sql) {
        this.sql = sql;
    }

    /**
     * Looks up where the extension lives (Supabase: schema "extensions", stock PostgreSQL: "public")
     * and whether the server has stats_since (PostgreSQL 17+).
     */
    public static StatStatementsReader create(Connection connection) throws SQLException {
        String schema;
        int serverVersion;
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("""
                     SELECT n.nspname, current_setting('server_version_num')::int
                     FROM pg_extension e JOIN pg_namespace n ON n.oid = e.extnamespace
                     WHERE e.extname = 'pg_stat_statements'""")) {
            if (!rs.next()) {
                throw new SQLException("pg_stat_statements is not installed in this database");
            }
            schema = rs.getString(1);
            serverVersion = rs.getInt(2);
        }
        String statsSince = serverVersion >= 170000 ? "s.stats_since" : "NULL::timestamptz";
        return new StatStatementsReader(selectSql(schema, statsSince));
    }

    private static String selectSql(String schema, String statsSince) {
        return """
                SELECT s.userid, s.dbid, s.queryid, s.toplevel, %s AS stats_since,
                       s.calls, s.total_exec_time, s.rows, s.shared_blks_hit, s.shared_blks_read,
                       r.rolname,
                       -- NULL when pg_stat_statements cannot read its query-text file. The row is
                       -- still kept: dropping it would empty the last snapshot, and the next poll
                       -- would count every statement's whole lifetime as new.
                       coalesce(s.query, '<text unavailable>') AS query
                FROM %s.pg_stat_statements s
                JOIN pg_roles r ON r.oid = s.userid
                WHERE s.dbid = (SELECT oid FROM pg_database WHERE datname = current_database())
                  -- Without pg_monitor other roles' rows have no queryid; they cannot be tracked.
                  AND s.queryid IS NOT NULL
                  -- The tool's own queries: the collector's role, and the roles the UI reads as.
                  AND s.userid <> (SELECT oid FROM pg_roles WHERE rolname = current_user)
                  AND r.rolname <> ALL (?)
                  -- Role DDL is recorded as written, password included; never copy it.
                  AND (s.query IS NULL OR s.query !~* '^\\s*(create|alter)\\s+(role|user)\\y')
                """.formatted(statsSince, schema);
    }

    public List<ObservedStatement> read(Connection connection, List<String> ignoredRoles) throws SQLException {
        List<ObservedStatement> observed = new ArrayList<>();
        Array roles = connection.createArrayOf("text", ignoredRoles.toArray());
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setArray(1, roles);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    observed.add(toObserved(rs));
                }
            }
        }
        return observed;
    }

    private static ObservedStatement toObserved(ResultSet rs) throws SQLException {
        StatementKey key = new StatementKey(rs.getLong("userid"), rs.getLong("dbid"), rs.getLong("queryid"),
                rs.getBoolean("toplevel"));
        OffsetDateTime statsSince = rs.getObject("stats_since", OffsetDateTime.class);
        Counters counters = new Counters(rs.getLong("calls"), rs.getDouble("total_exec_time"), rs.getLong("rows"),
                rs.getLong("shared_blks_hit"), rs.getLong("shared_blks_read"));
        Instant since = statsSince == null ? null : statsSince.toInstant();
        return new ObservedStatement(new Reading(key, since, counters), rs.getString("rolname"), rs.getString("query"));
    }
}
