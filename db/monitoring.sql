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
