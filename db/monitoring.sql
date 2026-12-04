-- The monitoring schema (DESIGN.md §4). Run as postgres after collector-role.sql.
-- Safe to run again: it only creates what is missing.

CREATE SCHEMA IF NOT EXISTS monitoring;

-- One row per successful poll.
CREATE TABLE IF NOT EXISTS monitoring.snapshot (
  id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  captured_at    timestamptz NOT NULL UNIQUE,
  -- The previous poll's time: the interval this snapshot's rows cover.
  -- NULL when no deltas were stored (first poll, or the first after a long gap).
  interval_start timestamptz,
  CHECK (interval_start < captured_at)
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

-- What one statement did between two polls. Only statements that were called.
-- The checks make the database refuse an impossible delta instead of storing it.
CREATE TABLE IF NOT EXISTS monitoring.statement_interval (
  snapshot_id        bigint           NOT NULL REFERENCES monitoring.snapshot (id) ON DELETE CASCADE,
  statement_id       bigint           NOT NULL REFERENCES monitoring.statement (id),
  calls              bigint           NOT NULL CHECK (calls > 0),
  total_exec_time_ms double precision NOT NULL CHECK (total_exec_time_ms >= 0),
  rows               bigint           NOT NULL CHECK (rows >= 0),
  shared_blks_hit    bigint           NOT NULL CHECK (shared_blks_hit >= 0),
  shared_blks_read   bigint           NOT NULL CHECK (shared_blks_read >= 0),
  -- Reset or re-created inside the interval: a lower bound, activity before the reset is lost.
  counters_restarted boolean          NOT NULL,
  PRIMARY KEY (snapshot_id, statement_id)
);

-- The chart reads one statement's intervals.
CREATE INDEX IF NOT EXISTS statement_interval_by_statement
  ON monitoring.statement_interval (statement_id, snapshot_id);

-- The collector's working state: the raw cumulative counters at the last poll, the source of
-- the next diff. Replaced in the same transaction as the intervals are written.
CREATE TABLE IF NOT EXISTS monitoring.baseline (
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
