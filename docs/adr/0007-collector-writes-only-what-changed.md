# 0007 Collector: write only what changed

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

Each poll, still in one transaction and still reading its starting point from the database:

1. read the previous poll's time and the last snapshot from `monitoring`;
2. read `pg_stat_statements`, diff against the last snapshot (`DeltaCalculator`, unchanged);
3. insert the poll, the statements seen for the first time (those not among the stored ids), and
   the deltas;
4. upsert only the readings that changed, delete only the entries that disappeared; commit.

The collector keeps no state between polls, so a restart or a failed poll needs no rule of its
own: the next poll starts from whatever the last commit left in the database.

## Measured after (12 polls under the same load)

| Per poll | Before | After |
|---|---|---|
| SQL statements | about 190 | 32 |
| Snapshot rows written | 174 | 12.6 (one per statement that ran) |

The statement and row counts follow from the design. Database time is not in the table: two runs
after the change gave 146 and 358 ms per poll, dominated by spikes of up to 0.7 s on Supabase's
free tier in statements the change did not touch (the read of `pg_stat_statements` itself, the
poll insert), so it could not be compared with the 95 ms before.

## Tests

`CollectorIT`: the stored snapshot equals what was read after new, changed, idle and vanished
statements; idle polls write no snapshot row (row versions unchanged); a restarted collector
continues from the stored snapshot. Putting back the full rewrite or leaving vanished rows each
fails one of them.

## Considered and not done

- **The last snapshot and statement ids cached in the collector's memory**, with the database as
  the recovery copy. Built and measured: it saves the two reads at the start of each poll, about
  5 ms for the snapshot and under 1 ms for the ids. It needed rules of its own: load with each
  connection, replace only after a commit, reload when the newest stored poll is not the cached
  one (tables emptied, another writer). Removed: a few milliseconds per poll did not pay for state
  that every reader of the collector has to reason about.
- **Reading `pg_stat_statements` without query text** (`pg_stat_statements(false)`), the
  optimisation PostgreSQL's documentation suggests for monitoring tools: 0.4 ms faster per poll
  here (0.8 to 0.4 ms for the read). It pays from thousands of statements, with the text then
  fetched only for new ones.

## Consequences

- The collector stays stateless; ADR 0002's argument for keeping the last snapshot in the
  database is unchanged.
- One collector per database stays the rule (DESIGN.md §2).
