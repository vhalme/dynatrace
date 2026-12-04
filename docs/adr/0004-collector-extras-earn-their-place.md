# 0004 Collector: every extra beyond the brief must earn its place

Status: accepted, 2026-12-04

## Context

The first version of the collector (PR #1) was written with an AI assistant. It worked, but a
review aimed at extras found several things AI tools tend to add because they sound careful:
graceful shutdown, connection health checks, tuning flags, defensive quoting. Each costs lines,
and the author must explain and change every line. The product should still stand out, so extras
are not removed on principle; each must have a concrete value: it serves the on-call engineer,
protects the correctness of the numbers, or carries a decision worth defending.

## Decision

**Removed:**

| Extra | Why it went |
|---|---|
| `ScheduledExecutorService`, shutdown hook, `awaitTermination` | A poll is one transaction, so stopping the process at any moment is safe: the database rolls back an unfinished poll when the connection closes. The shutdown hook added a second thread, and with it the only concurrency gap (closing the connection while a slow poll still used it). Replaced by a loop on the main thread: poll, sleep a full interval. Same guarantees (no overlap, fixed delay), no second thread. |
| `connection.isValid()` before every poll | An extra round trip every 15 s. Now a failed poll closes the connection and the next poll opens a new one, which also covers a dropped connection, and a failed start (previously a failed start left a connection without a reader, and every later poll failed). |
| Storing only statements with activity | Saved a few inserts, but made `statement.first_seen_at` the first *active* poll. Every observed statement is now inserted (`ON CONFLICT DO NOTHING`), so the time is true. |
| `reWriteBatchedInserts=true` | A performance setting with no measured need. |
| Quoting the extension's schema name | The name comes from PostgreSQL's own catalog. |
| `Counters.ZERO` | Used only by a test. |
| Advisory lock per poll (a second collector skips) | Nothing in this assignment runs two collectors; the lock only insured against forgetting to stop one, and the on-call engineer gains nothing from it. Instead the README says to run one collector per database. In production, where a rolling deployment briefly runs two instances, it is the first thing to add (DESIGN.md §2, §9). |

**Kept, with the value each one has:**

| Extra | Value |
|---|---|
| 7-day retention | The free tier's 500 MB would fill in weeks and the database would turn read-only. |
| `stats_since` and the lower-counter guard | Exact reset detection on PostgreSQL 17, a fallback on 14-16 (ADR 0003). |
| `sslmode=require` for a remote database | The password never crosses the network unencrypted. |
| `ApplicationName=mdm-collector` | The monitoring tool identifies itself in `pg_stat_activity`. |
| CHECK constraints on deltas | The database refuses an impossible delta even if the Java code is wrong. |
| Log line with the number of restarted counters | A reset is visible while it happens, for example with `load.js reset`. |
| `Config.toString()` without the password | The configuration is logged at start. |

## Consequences

- The collector is about 590 lines of main code, down from 650.
- Verified against Supabase with `load.js run`: the collector was killed with `kill -9` and started
  again; the first poll after the restart covered exactly the seconds since the last committed
  poll, with nothing lost or counted twice.
- Future extras are added only with the one-sentence value written down.
