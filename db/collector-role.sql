-- The collector's own database role (DESIGN.md §3).
-- Run once as postgres, before monitoring.sql. Replace the password first.
--
-- Its own role is how the collector's queries are excluded: they are recorded under this role,
-- and the collector skips its own userid. Nothing depends on query text.

CREATE ROLE mdm_collector LOGIN PASSWORD 'CHANGE-ME';

-- Read every role's statements in pg_stat_statements; without it other roles' rows have no
-- queryid or text. (On Supabase, postgres may grant pg_monitor, not pg_read_all_stats.)
GRANT pg_monitor TO mdm_collector;

-- A struggling database must not make the monitor hang.
ALTER ROLE mdm_collector SET statement_timeout = '10s';

-- Supabase keeps the extension in its own schema.
DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'extensions') THEN
    GRANT USAGE ON SCHEMA extensions TO mdm_collector;
  END IF;
END $$;

-- pg_stat_statements records statements as they were written, so the password above is now in
-- it. The monitoring schema is readable with the public key: clear the statistics.
SELECT pg_stat_statements_reset();
