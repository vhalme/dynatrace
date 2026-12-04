# 0007 Collector: write only what changed, with memory as a cache of the database

Status: accepted, 2026-12-04. Changes a consequence of [ADR 0002](0002-monitoring-tables.md).

## Context

A monitor must not become a load on the database it watches. The first collector rewrote the
whole last snapshot on every poll (delete all, insert all) and offered every statement to the
`statement` table again, chosen for being obviously correct. Measured from `pg_stat_statements`,
under the collector's own role, over 322 polls on Supabase with `load.js run`:

- about 190 SQL statements per poll, to record about 12 changes;
- 174 snapshot rows written per poll (87 deleted, 87 inserted), about 1 million dead rows a day
  for autovacuum;
- about 95 ms of database time per poll.

All of it scales with everything `pg_stat_statements` holds, not with what happened.

## Decision

**The database holds the truth; the collector's memory is a cache of what its last committed
poll left there.** The cache holds the time of the last poll, the last snapshot and the statement
ids. Each poll, still in one transaction:

1. read `pg_stat_statements`, diff against the cached snapshot (`DeltaCalculator`, unchanged);
2. insert the poll, the statements seen for the first time, and the deltas;
3. upsert only the readings that changed, delete only the entries that disappeared;
4. commit, then replace the cache with what was read.

The cache is never ahead of the database:

- **Loaded** with each new connection: at start, and after any failed poll, because a failed poll
  closes the connection.
- **Replaced** only after a commit.
- **Reloaded** when the database no longer ends where the cache says: each poll compares the
  newest stored `polled_at` with the cached one. That catches tables emptied while the collector
  runs (DESIGN.md tells you to do that when changing the ignored roles), and another writer.
  Without this check the cache would silently diverge; after a later restart, unchanged statements
  would look first seen and be counted with their whole lifetime.

New statements are inserted with a plain `INSERT`: if one were already stored the cache would be
wrong, the poll fails, and the next one reloads.

## Measured after (12 polls under the same load)

| Per poll | Before | After |
|---|---|---|
| SQL statements | about 190 | 30 |
| Snapshot rows written | 174 | 12.4 (one per statement that ran) |
| Database time | about 95 ms | 34 ms |

The before figures average a longer run with more varied load, so the time comparison is
approximate; the statement and row counts follow from the design. A `kill -9` and restart during
the run: the first poll after it covered exactly the 38 seconds since the last committed poll,
with calls in proportion, and no restart flags.

## Tests

- `CollectorIT`: a restarted collector continues from the stored snapshot; the stored snapshot
  equals what was read after new, changed, idle and vanished statements; idle polls write no
  snapshot row (row versions unchanged); tables emptied while running make the next poll start
  over with a complete snapshot. Putting back the old full rewrite, leaving vanished rows, or
  removing the reload check each fails one of them.
- Not caught by a test: a cache that is never updated after a commit. The reload check then
  reloads it every poll: the numbers stay right and only the saving is lost. The live
  measurement above is what shows it.

## Measured and not done

Reading `pg_stat_statements` without query text (`pg_stat_statements(false)`), the optimisation
PostgreSQL's documentation suggests for monitoring tools: 0.4 ms faster per poll here (0.8 to
0.4 ms for the read). Not worth the extra code at this size; it pays from thousands of statements,
with the text then fetched only for new ones.

## Consequences

- The collector holds state in memory again, but only as a cache with explicit rules; ADR 0002's
  argument for keeping the last snapshot in the database stands, since the database copy is what
  a restart and a failure recover from.
- One collector per database stays the rule (DESIGN.md §2); a second writer is detected by the
  reload check and costs reloads, not wrong numbers, as long as their polls do not overlap.
