-- The monitoring schema (DESIGN.md §4). Run as postgres after collector-role.sql.
-- Safe to run again: it only creates what is missing.

CREATE SCHEMA IF NOT EXISTS monitoring;

-- One row per successful poll: when the collector looked.
CREATE TABLE IF NOT EXISTS monitoring.poll (
  id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  polled_at      timestamptz NOT NULL UNIQUE,
  -- The previous poll's time: the window this poll's deltas cover.
  -- NULL when no deltas were stored (first poll, or the first after a long gap).
  interval_start timestamptz,
  CHECK (interval_start < polled_at)
);

-- One row per pg_stat_statements entry ever seen. The SQL text is stored once, here.
CREATE TABLE IF NOT EXISTS monitoring.statement (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  userid        oid         NOT NULL,
  dbid          oid         NOT NULL,
  queryid       bigint      NOT NULL,
  toplevel      boolean     NOT NULL,
  role_name     text        NOT NULL,
  query         text        NOT NULL,
  first_seen_at timestamptz NOT NULL,
  UNIQUE (userid, dbid, queryid, toplevel)
);

-- What one statement did between the previous poll and this one. Only statements that were called.
-- The checks make the database refuse an impossible delta instead of storing it.
CREATE TABLE IF NOT EXISTS monitoring.statement_delta (
  poll_id            bigint           NOT NULL REFERENCES monitoring.poll (id) ON DELETE CASCADE,
  statement_id       bigint           NOT NULL REFERENCES monitoring.statement (id),
  calls              bigint           NOT NULL CHECK (calls > 0),
  total_exec_time_ms double precision NOT NULL CHECK (total_exec_time_ms >= 0),
  rows               bigint           NOT NULL CHECK (rows >= 0),
  shared_blks_hit    bigint           NOT NULL CHECK (shared_blks_hit >= 0),
  shared_blks_read   bigint           NOT NULL CHECK (shared_blks_read >= 0),
  -- Reset or re-created inside the interval: a lower bound, activity before the reset is lost.
  counters_restarted boolean          NOT NULL,
  PRIMARY KEY (poll_id, statement_id)
);

-- The chart reads one statement's deltas.
CREATE INDEX IF NOT EXISTS statement_delta_by_statement
  ON monitoring.statement_delta (statement_id, poll_id);

-- The readings of pg_stat_statements at the last poll: raw cumulative counters, one row per
-- entry. The next poll subtracts them from its own readings. Replaced in the same transaction as
-- the deltas are written.
CREATE TABLE IF NOT EXISTS monitoring.last_snapshot (
  userid             oid              NOT NULL,
  dbid               oid              NOT NULL,
  queryid            bigint           NOT NULL,
  toplevel           boolean          NOT NULL,
  stats_since        timestamptz,     -- NULL before PostgreSQL 17
  calls              bigint           NOT NULL,
  total_exec_time_ms double precision NOT NULL,
  rows               bigint           NOT NULL,
  shared_blks_hit    bigint           NOT NULL,
  shared_blks_read   bigint           NOT NULL,
  PRIMARY KEY (userid, dbid, queryid, toplevel)
);

-- The collector writes; it has no rights on the shop's tables.
GRANT USAGE ON SCHEMA monitoring TO mdm_collector;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA monitoring TO mdm_collector;

-- ---------------------------------------------------------------------------------------------
-- Read side (DESIGN.md §5): what the page calls through Supabase's Data API with the public key.
-- Times are taken from the database clock (now()), never the browser's.
-- Each function is dropped first: CREATE OR REPLACE cannot change a function's returned columns,
-- so adding a column and running this file again would otherwise fail.

-- One row per statement with activity in the last window_minutes, for the top-queries table.
-- Only polls whose whole interval lies in the window count, so the window can miss at most one
-- poll interval at its start, and never counts activity from before it. No LIMIT: the page sorts
-- by total, mean or calls, and a LIMIT chosen for one order would hide rows of another.
DROP FUNCTION IF EXISTS monitoring.top_queries(int);
CREATE FUNCTION monitoring.top_queries(window_minutes int DEFAULT 15)
RETURNS TABLE (
  statement_id       bigint,
  role_name          text,
  query              text,
  calls              bigint,
  total_exec_time_ms double precision,
  mean_exec_time_ms  double precision,  -- total / calls over the window, never a mean of means
  share_of_total     double precision,  -- this statement's part of all database time in the window
  rows_per_call      double precision,
  buffers_per_call   double precision   -- shared blocks hit + read: the "work" per call
)
LANGUAGE sql STABLE AS $$
  WITH per_statement AS (
    SELECT d.statement_id,
           sum(d.calls)                                AS calls,
           sum(d.total_exec_time_ms)                   AS total,
           sum(d.rows)                                 AS rows,
           sum(d.shared_blks_hit + d.shared_blks_read) AS buffers
    FROM monitoring.statement_delta d
    JOIN monitoring.poll p ON p.id = d.poll_id
    WHERE p.interval_start >= now() - make_interval(mins => window_minutes)
    GROUP BY d.statement_id
  )
  SELECT s.id, s.role_name, s.query, ps.calls, ps.total,
         ps.total / ps.calls,
         ps.total / nullif(sum(ps.total) OVER (), 0),
         ps.rows::double precision / ps.calls,
         ps.buffers::double precision / ps.calls
  FROM per_statement ps
  JOIN monitoring.statement s ON s.id = ps.statement_id
  ORDER BY ps.total DESC
$$;

-- One row per poll in the window for one statement, for its chart.
-- calls 0 and mean NULL: the collector looked and the statement did not run.
-- calls NULL: no interval to report (first poll, or the first after the collector was down),
-- so the chart shows a gap instead of a zero.
-- interval_seconds: usually the poll interval, longer after a failed poll. The chart divides by
-- it, so a longer interval does not look like a burst of calls.
-- The window is the same as top_queries': intervals that start inside it (or, for a gap, polls).
DROP FUNCTION IF EXISTS monitoring.query_series(bigint, int);
CREATE FUNCTION monitoring.query_series(statement_id bigint, window_minutes int DEFAULT 15)
RETURNS TABLE (
  polled_at          timestamptz,
  interval_seconds   double precision,
  calls              bigint,
  mean_exec_time_ms  double precision
)
LANGUAGE sql STABLE AS $$
  SELECT p.polled_at,
         extract(epoch FROM p.polled_at - p.interval_start),
         CASE WHEN p.interval_start IS NULL THEN NULL ELSE coalesce(d.calls, 0) END,
         d.total_exec_time_ms / d.calls
  FROM monitoring.poll p
  LEFT JOIN monitoring.statement_delta d
         ON d.poll_id = p.id AND d.statement_id = query_series.statement_id
  WHERE coalesce(p.interval_start, p.polled_at) >= now() - make_interval(mins => window_minutes)
  ORDER BY p.polled_at
$$;

-- When the collector last stored a poll, and how long ago on the database clock: the page warns
-- when the data is stale instead of showing old numbers as current.
DROP FUNCTION IF EXISTS monitoring.collector_status();
CREATE FUNCTION monitoring.collector_status()
RETURNS TABLE (last_poll_at timestamptz, seconds_since_last_poll double precision)
LANGUAGE sql STABLE AS $$
  SELECT max(polled_at), extract(epoch FROM now() - max(polled_at))
  FROM monitoring.poll
$$;

-- On Supabase the page runs as anon (public key). Plain PostgreSQL, as in the tests, has no such
-- roles. Reading the tables is granted by the brief's supabase-expose-monitoring.sql.
DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'anon') THEN
    GRANT EXECUTE ON FUNCTION monitoring.top_queries(int), monitoring.query_series(bigint, int),
                              monitoring.collector_status() TO anon, authenticated;
  END IF;
END $$;
