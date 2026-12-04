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
-- Read side (DESIGN.md §5, ADR 0006): the one function the page calls, through Supabase's Data
-- API with the publishable key. The page keeps the last hour of deltas itself and derives its
-- table and charts from them; this function hands it that hour once, and afterwards only the
-- polls it does not have yet.
--
-- after: the polled_at of the newest poll the page holds (NULL on first load). A time, not a poll
-- id, so the cursor stays valid if the tables are emptied and ids start again.
-- One JSON document, so the Data API's row limit does not apply. now and last_poll_at come from
-- the database clock: the page never uses the browser's clock for windows or staleness.
-- Dropped first: CREATE OR REPLACE cannot change what a function returns.
DROP FUNCTION IF EXISTS monitoring.feed(timestamptz);
CREATE FUNCTION monitoring.feed(after timestamptz DEFAULT NULL)
RETURNS jsonb
LANGUAGE sql STABLE AS $$
  WITH new_polls AS (
    SELECT p.id, p.polled_at,
           extract(epoch FROM p.polled_at - p.interval_start)::double precision AS interval_seconds  -- NULL: a gap
    FROM monitoring.poll p
    WHERE p.polled_at > greatest(coalesce(after, '-infinity'), now() - interval '60 minutes')
  ), new_deltas AS (
    SELECT d.poll_id, d.statement_id, d.calls, d.total_exec_time_ms, d.rows,
           d.shared_blks_hit + d.shared_blks_read AS buffers
    FROM monitoring.statement_delta d
    JOIN new_polls p ON p.id = d.poll_id
  )
  SELECT jsonb_build_object(
    'now', now(),
    'last_poll_at', (SELECT max(polled_at) FROM monitoring.poll),
    'polls', coalesce((SELECT jsonb_agg(jsonb_build_object(
                 'id', id, 'polled_at', polled_at, 'interval_seconds', interval_seconds) ORDER BY polled_at)
               FROM new_polls), '[]'),
    -- Rows as arrays, not objects: the same data in a third of the bytes.
    'deltas', coalesce((SELECT jsonb_agg(jsonb_build_array(
                 poll_id, statement_id, calls, total_exec_time_ms, rows, buffers) ORDER BY poll_id, statement_id)
               FROM new_deltas), '[]'),
    'statements', coalesce((SELECT jsonb_agg(jsonb_build_object(
                 'id', s.id, 'role_name', s.role_name, 'query', s.query))
               FROM monitoring.statement s
               WHERE s.id IN (SELECT statement_id FROM new_deltas)), '[]'))
$$;

-- On Supabase the page runs as anon (publishable key). Plain PostgreSQL, as in the tests, has no
-- such roles. Reading the tables is granted by the brief's supabase-expose-monitoring.sql.
DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'anon') THEN
    GRANT EXECUTE ON FUNCTION monitoring.feed(timestamptz) TO anon, authenticated;
  END IF;
END $$;
