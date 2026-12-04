# Mini Database Monitor

A home assignment. A Java collector reads PostgreSQL's `pg_stat_statements` every 15 seconds and
stores what each statement did in that interval. A one-page React UI shows the top queries of
the last 5, 15 or 60 minutes and, for one query, its latency and calls over time.

![Top queries with one query expanded, after an index was dropped](docs/img/2-regress.png)

| | |
|---|---|
| The brief | [docs/BRIEF.md](docs/BRIEF.md) |
| Design: delta rule, tables, read side, UI | [docs/DESIGN.md](docs/DESIGN.md) |
| Decisions, one per file | [docs/adr/](docs/adr/) |
| Where the AI was wrong | [docs/AI-LOG.md](docs/AI-LOG.md) |

## Run it

**Provider: Supabase** (free tier, PostgreSQL 17, session pooler). The UI reads the `monitoring`
schema through Supabase's Data API with the public key, so there is no backend API of my own.

Needs Java 21, Node 20.19+ for the UI (18+ is enough for `load.js`), and Docker for the
integration tests.

1. **Database.** In the Supabase SQL editor, as `postgres`:
   1. [`db/collector-role.sql`](db/collector-role.sql): the collector's own role. Replace
      `CHANGE-ME` with a password first.
   2. [`db/monitoring.sql`](db/monitoring.sql): the tables and the one function the UI calls.
   3. `db/supabase-expose-monitoring.sql` from the [brief's repository](https://github.com/maayanosh/mini-database-monitor-assignment), then add
      `monitoring` to "Exposed schemas" in the Data API settings. Check that the setting stuck
      after saving.
2. **Config.** `cp .env.example .env` and fill it in. `DATABASE_URL` is the collector role's
   session-pooler URL (user `mdm_collector.<project-ref>`). The UI only gets the `VITE_` values.
3. **Workload.** From `load/` in the [brief's repository](https://github.com/maayanosh/mini-database-monitor-assignment), with the admin connection string,
   not the collector's:
   ```bash
   npm install
   set -a && . /path/to/this/repo/.env && set +a
   DATABASE_URL="$ADMIN_DATABASE_URL" node load.js seed
   DATABASE_URL="$ADMIN_DATABASE_URL" node load.js run
   ```
4. **Collector.**
   ```bash
   cd collector
   set -a && . ../.env && set +a
   ./mvnw -q compile exec:java
   ```
5. **UI.**
   ```bash
   cd ui && npm install && npm run dev
   ```

**Tests.** `cd collector && ./mvnw verify`: unit tests, and integration tests against a real
PostgreSQL 17 with `pg_stat_statements` in Docker (Testcontainers). `cd ui && npm test`: the
page's pure functions.

## Use cases and how each was verified

The manual scenarios ran on 2026-12-04 against Supabase with `load.js run`. Screenshots are in
[docs/img/](docs/img/).

1. **As an on-call engineer, I can see which queries consumed the most database time in the last
   15 minutes, and how often they ran.**
   - Manual: with `load.js run`, the order-total query (a missing foreign-key index), the
     weekly report (a sequential scan) and the `UPDATE products` that waits on locks lead by
     total time; the customer lookup leads by calls
     ([baseline](docs/img/1-baseline.png)).
   - Tests: `CollectorIT.firstPollStoresNoDeltas_thenEachIntervalHasTheExactCalls` (exact calls
     per interval); `derive.test.ts` (window, mean = total / calls, share).
   - The monitor does not measure itself: `CollectorIT.ownQueries_ignoredRoles_andPasswords_neverReachMonitoring`.

2. **As a developer, after a deploy I can see that one query got slower, and why.**
   - Manual: `load.js regress` drops an index. "Orders by customer" went from 13 to 24 ms mean
     in the window, up to 186 ms per interval, and from **13 to 1,121 blocks per call**: many
     blocks for few rows is the missing-index signal. After `heal`, latency returned and calls
     per minute recovered ([regress](docs/img/2-regress.png), [heal](docs/img/3-heal.png)).

3. **As an on-call engineer, a statistics reset (by a DBA, a provider restart or eviction) does
   not show up as a spike, a negative value or calls counted twice.**
   - Tests: `DeltaCalculatorTest`, one named case per rule;
     `CollectorIT.realReset_thenMoreCallsThanBefore_storesTheTrueCountFlagged` (a real reset,
     after which the counter has grown past its old value); `DeltaRuleSimulationTest` (2,000
     random histories of calls, resets, evictions and gaps, checked against the true count).
   - Manual: `load.js reset` mid-run. The collector logged "10 with restarted counters", the
     page showed one short interval and no spike ([reset](docs/img/4-reset.png)).

4. **As a developer, a query that appears for the first time is counted from its first call.**
   - Tests: `DeltaCalculatorTest` (first seen);
     `CollectorIT.newStatementWhoseFirstRunSpansAPoll_isCounted` (`pg_stat_statements` hides a
     statement until its first run finishes).

5. **As an on-call engineer, I can tell when the numbers are not current.**
   - Manual: collector stopped for two minutes. The page said "The collector has not reported
     for 1 min. The numbers below are not current." After a restart the two minutes were stored
     as one longer interval, shown as calls per minute, not a burst
     ([stopped](docs/img/5-collector-stopped.png), [restarted](docs/img/6-collector-restarted.png)).
   - Tests: `CollectorIT.restartedCollector_continuesFromTheStoredSnapshot_countingEachCallOnce`,
     `CollectorIT.droppedConnection_failsOnePoll_thenReconnects_withNothingLostOrCountedTwice`;
     `store.test.ts`, `format.test.ts` (calls per minute).

## Key decisions and trade-offs

**The delta rule** ([DESIGN.md §1](docs/DESIGN.md)). `pg_stat_statements` holds running totals
per statement since its entry was created. Each poll subtracts the last snapshot from the
current reading:

| Situation | Stored for the interval |
|---|---|
| First poll, or the previous poll is older than 10 intervals | nothing; only the snapshot. An hour in one interval would look like a spike; the chart shows a gap |
| Statement not in the last snapshot | its whole reading: it was created in this interval |
| `stats_since` moved, or a whole-number counter went down | the whole reading, flagged `counters_restarted` |
| Otherwise | current minus last snapshot |

- **`stats_since` (PostgreSQL 17)** detects every reset, also one after which the counter has
  already grown past its old value, which "current < previous" misses. Counters going down is
  the fallback for PostgreSQL 14-16.
- **The restart flag is kept** ([ADR 0003](docs/adr/0003-intervals-with-a-counter-restart.md)).
  Calls between the last poll and a reset are gone at the source, so a flagged interval is a
  lower bound. The flag keeps those points identifiable instead of hiding them.
- **Total time is never compared** to detect a restart. Through Supabase's pooler a float can
  read back a last digit lower; that was a real bug, found live and fixed (DESIGN.md §8).

**One poll is one transaction** ([DESIGN.md §2](docs/DESIGN.md)). The deltas and the new last
snapshot are written together, so a failed poll stores nothing and the next one covers a longer
interval: nothing lost, nothing counted twice. The collector keeps no state between polls; a
restart continues from the snapshot in the database. Each poll writes only what changed: about
32 statements and 13 snapshot rows per poll instead of 190 and 174
([ADR 0007](docs/adr/0007-collector-writes-only-what-changed.md)).

**The tool's own queries are excluded by identity, not text** ([DESIGN.md §3](docs/DESIGN.md)).
The collector runs as its own role and skips its own `userid`; the UI's Data API roles are
skipped by name (`IGNORED_ROLES`). Role DDL is never copied, because it can contain a password
and `monitoring` is readable with the public key.

**Tables** ([ADR 0002](docs/adr/0002-monitoring-tables.md)): `poll` (when the collector looked),
`statement` (the SQL text, stored once), `statement_delta` (one row per statement that ran in an
interval), `last_snapshot` (the raw totals the next poll subtracts). Mean time is never stored;
it is total / calls, so a window's mean is never an average of averages.

**The UI is local-first** ([ADR 0006](docs/adr/0006-read-side-local-first.md)). One function,
`monitoring.feed(after)`, returns the last hour once (15 kB compressed) and then only the new
poll on each refresh (about 3 kB). The page holds the hour and derives the table and charts with
pure functions, so a window switch, a sort or a row click makes no request. Own SVG chart instead
of a library: the JavaScript went from 262 to 87 kB.

**Small on purpose** ([ADR 0004](docs/adr/0004-collector-extras-earn-their-place.md)). Plain
Java, no framework, a poll-and-sleep loop on one thread. Each extra had to have a one-sentence
value; a scheduler, a shutdown hook, an advisory lock and an in-memory cache were built and taken
out again.

## Limits

- **One collector per database.** Two polling at the same moment would count an interval twice.
- **A flagged interval is a lower bound**, and the chart does not mark it yet.
- **The UI's ceiling is a few hundred statements active per interval**; beyond that the server
  must aggregate (ADR 0006).
- **Only finished statements are visible.** A query that runs for ten minutes appears when it
  ends; what is running now is in `pg_stat_activity`, which this tool does not read.
- **Utility statements are shown as recorded** (`BEGIN`, `COMMIT`, `SET`; `track_utility` is on).
- **Changing `IGNORED_ROLES`** makes old entries look new; clear the monitoring tables when you do
  (DESIGN.md §1).

## AI usage

I used **Claude Code** (Claude Opus 5.5, and Fable 5.2 for parts of the design) throughout:

- **Design:** discussing the delta rule, the tables and the UI architecture. I decided; the
  decisions and rejected alternatives are in the ADRs.
- **Code and tests:** written with the AI, reviewed by me commit by commit.
- **Review:** each pull request went to an independent reviewer agent, and its findings were then
  checked against the code and a real PostgreSQL before anything changed.
- **Verification:** checking PostgreSQL and Supabase behaviour on the real server, measuring the
  collector's cost, and driving the browser for the screenshots.

**Where it was wrong.** A reviewer agent found a real bug: a statement missing from the last
snapshot would be stored with its whole lifetime as one 15-second delta. It proposed a guard
(skip a statement whose `stats_since` is before the previous poll), and the main agent accepted
it and said it had checked it against the edge cases. It had not. The guard would also drop the
first run of any new statement whose first execution spans a poll: `pg_stat_statements` hides a
statement until its first run finishes, then dates `stats_since` to its start. It was caught when
the assumption was tested on a local PostgreSQL 17 during implementation. The guard was reverted, the
cause was fixed instead (rows with unreadable query text were being dropped), and the case became
a test (`newStatementWhoseFirstRunSpansAPoll_isCounted`).

[docs/AI-LOG.md](docs/AI-LOG.md) has seven such cases, recorded as they happened, including
design defaults I overruled: names, defensive extras, a restart flag the AI wanted to remove, and
a UI that asked the database on every click.

## Next steps

- Mark flagged intervals on the chart.
- Percentiles: `pg_stat_statements` has only mean and stddev, and a mean hides the tail.
- A sessions view from `pg_stat_activity` for queries running now.
- An advisory lock per poll, for deployments that can briefly run two collectors.
- At scale: read `pg_stat_statements` without query text and fetch text only for new entries;
  aggregate on the server; publish readings to a log and run the diff as a keyed consumer.
