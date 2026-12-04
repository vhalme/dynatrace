# 0002 Monitoring tables: four tables, deltas computed in Java, last snapshot in the database

Status: accepted, 2026-12-04

## Context

The collector turns cumulative `pg_stat_statements` counters into per-interval deltas and stores
them in the `monitoring` schema (brief §2.1: "store what happened between two polls, not the raw
totals"). The page reads them to show the top queries over a window and one query's history.
The free tier allows 500 MB, of which the shop's seed data takes about 190 MB.

## Decision

Four tables (`db/monitoring.sql`, DESIGN.md §4):

| Table | Holds | Why it exists |
|---|---|---|
| `poll` | one row per poll: `polled_at`, `interval_start` | records that a poll happened, independent of whether any query ran |
| `statement` | one row per entry ever seen; SQL text and role, stored once | the text is stored once, not every 15 seconds |
| `statement_delta` | per statement per poll: the five deltas since the previous poll, `counters_restarted` | the data the page reads |
| `last_snapshot` | the readings of `pg_stat_statements` at the last poll, one row per entry | what the next poll subtracts from, committed with the deltas |

The deltas are computed by a pure Java function (`DeltaCalculator`) and written in the same
transaction as the new last snapshot. CHECK constraints (`calls > 0`, every other delta `>= 0`) make
the database refuse an impossible delta instead of storing it.

## Names

First proposed as `snapshot`, `statement_interval` and `baseline`; changed on review by the
author. "Snapshot" was the table of poll times, which holds no values, while the table of raw
readings, the actual snapshot of `pg_stat_statements`, was called "baseline", which suggests a
long-term normal value. The names now say what each table holds and match the Java code
(`previousPollAt`, `Reading`, `StatementDelta`).

## Alternatives considered

**No `poll` table; interval start and end on each delta row.** Rejected. Delta rows
exist only for statements that were called, so a missing row would mean either "not called" or
"the collector was not running". The page must show the first as 0 and the second as a gap. The
poll table also gives "last collected" when the database is idle, and marks the polls that
stored no deltas (first poll, first after a long gap).

**No `statement` table; SQL text on every delta row.** Rejected. It saves a join, but stores
each text again every 15 seconds: hundreds of statements, 5,760 polls a day, texts up to several
KB. That is hundreds of MB a week against a 500 MB limit.

**Last snapshot in the collector's memory instead of a table.** Rejected, though simpler (no table,
no replace per poll, about 30 fewer lines). After a collector restart the memory is empty and one
interval is lost as a gap. Worse, two collectors running at the same time would each diff
against their own memory and both write the same interval: double counting. With the last
snapshot in the database, read and replaced in the transaction that holds an advisory lock, a second
collector skips while the first holds the lock, and any collector continues from the last
committed poll. A poll that fails writes nothing and the next one diffs against the old
last snapshot: one longer interval, nothing lost or counted twice.

**Skip a statement's delta when its counters restarted, or drop the `counters_restarted`
flag.** Considered on review; see [ADR 0003](0003-intervals-with-a-counter-restart.md).

**Store the raw cumulative counters and compute the deltas when reading (SQL `lag()`).** Rejected:
the brief asks for per-interval deltas, not raw totals. It would keep the raw data and let the
delta logic be fixed later, but every read would repeat the reset handling, and the page's
queries would carry the logic that most needs testing.

**Compute the deltas in SQL (one `INSERT ... SELECT` joining `pg_stat_statements` with
`last_snapshot`).** Rejected. It would move no data to Java and shrink the collector to a loop, but
the delta rule would become a long SQL `CASE` that can only be tested against a running
database. As a Java function every rule has a unit test that runs in milliseconds (brief §3).

## Consequences

- Restart and reset handling lives in one place, `DeltaCalculator`, and its tests.
- Storage grows with active statements per poll, not with text size; polls older than
  7 days are deleted, and their deltas go with them (`ON DELETE CASCADE`).
- `last_snapshot` is rewritten every poll (delete and insert, a few hundred rows). Upserting only the
  changed rows is cheaper and listed as a next step.
- Rows in `statement` are never deleted. They are few (bounded by `pg_stat_statements.max`, 5000)
  and the history of an evicted statement keeps its text.
