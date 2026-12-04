# Design

Status per section: **Decided** (with date) or **Proposed**. Facts about PostgreSQL and
Supabase that were checked only against documentation or source are listed in §8 and are
verified on the real server before code relies on them.

## 1. The delta rule — Decided 2026-12-04

A counter is one `pg_stat_statements` entry, keyed by `(userid, dbid, queryid, toplevel)`.
Only entries of the current database are read. For each entry at each poll:

| Situation | Delta for the interval | Why |
|---|---|---|
| First poll ever (no previous poll) | none; store the last snapshot only | the counters cover an unknown period; counting them would put hours into 15 s |
| Previous poll older than 10 poll intervals (collector was down) | none; store the last snapshot only | the total would be right but would land in one interval and show as a spike; the chart shows a gap instead |
| No last-snapshot row for this entry | `current` | the entry was created after the previous poll, so all of it happened in this interval |
| `stats_since` differs from the last snapshot's | `current`, flagged `counters_restarted` | the entry was reset or re-created; exact, also when the counter has already grown past its old value |
| Any whole-number counter lower than in the last snapshot | `current`, flagged | guard, and the only signal on PG 14-16; total time is a float and is left out (§8) |
| Otherwise | `current - last snapshot` | normal interval |
| Last-snapshot row with no current entry | none; the row is dropped | evicted or reset and not run since |

Rows are written only when delta `calls > 0`.

**Why `stats_since` (PG 17+).** A counter can start again from zero after a manual reset of
everything, a reset of one entry, eviction (`pg_stat_statements.max` reached) or a restart
that lost the statistics file. In the PostgreSQL 17 source `stats_since` is set only when an
entry is allocated, every reset removes the entry, and a clean shutdown saves and reloads it.
So "`stats_since` moved" is true exactly when the counters restarted. The usual test,
"current < previous", misses a reset after which the counter has already grown past its old
value; the delta is then silently too small.

**What cannot be recovered.** Activity between the last poll and a reset is gone at the
source, so a flagged interval is a lower bound: anywhere between 0 and the true value, never
negative or inflated. One short interval in a 15-minute window (60 intervals) changes the window's
total by at most about 1/60. The flag keeps these points identifiable, so they can be marked on the
chart or excluded later. Not storing them instead would show a statement that ran as "0 calls",
which is worse than a lower bound. ([ADR 0003](adr/0003-intervals-with-a-counter-restart.md)) Time is added to the counters when a statement
*finishes*: a ten-minute query lands whole in the interval where it ended. Failed and
cancelled statements are never counted by `pg_stat_statements`.

**The last snapshot must be complete.** "No last-snapshot row" means "first seen" only if every
entry the previous poll could see is in the last snapshot, so the reader never drops an entry it
can see (entries with unreadable text are kept). `stats_since` cannot replace this: a statement is
invisible during its first run and appears with `stats_since` at its start.

**Known limit.** Changing `IGNORED_ROLES` between runs makes old entries look first-seen.
Clear the monitoring data when changing it, with
`TRUNCATE monitoring.statement_delta, monitoring.poll, monitoring.last_snapshot RESTART IDENTITY`:
the page notices the restarted poll ids and drops what it holds.

Counters diffed: `calls`, `total_exec_time`, `rows`, `shared_blks_hit`, `shared_blks_read`.
Mean time is never stored; it is `total / calls`. `min`, `max` and `stddev` are since the
entry's creation, not per interval, and are not used.

## 2. One poll is one transaction — Decided 2026-12-04

1. Read `now()` (the database clock) and the entries from `pg_stat_statements`. The
   extension's schema is looked up once at startup from `pg_extension`, because Supabase has it
   in `extensions` and a stock server in `public`.
2. Take the previous poll and the last snapshot from the collector's cache of the database
   (reloaded first if the newest stored poll is not the cached one).
3. `DeltaCalculator.diff(previous, current)`: a pure function, no JDBC.
4. Insert the poll row, the statements seen for the first time and the `statement_delta` rows;
   upsert the snapshot rows that changed and delete the ones that disappeared; delete polls
   older than 7 days (their deltas cascade); commit; then update the cache.

Only what changed is written: about 30 statements per poll instead of about 190 (ADR 0007). The
last snapshot lives in the database and is updated in the same transaction as the deltas are
written; the collector's memory is only a cache of it, loaded with each connection. A failed poll writes nothing, so the next one diffs against the old last snapshot:
one longer interval, nothing lost and nothing counted twice. A restarted collector continues
from the stored last snapshot.

**One collector per database.** Two collectors polling at the same moment would both subtract
from the same last snapshot and store the same interval twice. Nothing in this assignment runs
two; the README says so. In production, where a rolling deployment briefly runs the old and the
new instance together, a transaction-scoped advisory lock taken as the poll's first statement
would make a second collector skip (ADR 0004).

## 3. The tool's own queries — Decided 2026-12-04, verified on Supabase (§8)

Excluded by identity, not by query text.

- The collector connects as its own role `mdm_collector`: LOGIN, member of `pg_monitor`, DML
  on the `monitoring` tables, nothing on the shop's tables. It skips entries of its own
  `userid`. The load generator runs as `postgres`, so the shop and the tool never share one.
  Without the grant, other roles' entries have a NULL `queryid` and cannot be keyed.
- The UI reads through Supabase's Data API as other roles; they are skipped by role name
  (`IGNORED_ROLES`, default `authenticator,anon,authenticated`).
- Role DDL (`CREATE/ALTER ROLE|USER ...`) is never copied. `pg_stat_statements` keeps utility
  statements verbatim, password included, and `monitoring` is readable with the public key.
  The setup script also ends with `pg_stat_statements_reset()`.
- `statement_timeout` is set on the role, so the monitor cannot hang on a struggling database.

**Fallback** if the provider refuses the role or the grant: connect as the shop's role, start
every collector statement with `/* mdm-collector */` and filter on that marker. Weaker: it
depends on text, and the driver's `BEGIN`/`COMMIT` share entries with the shop's.

## 4. Tables — Decided 2026-12-04

`db/monitoring.sql`, run once as `postgres` (also the test container's init script).

```
monitoring.poll                one row per successful poll: when the collector looked
  id bigint identity PK, polled_at timestamptz, interval_start timestamptz null (first poll)

monitoring.statement           one row per pg_stat_statements entry ever seen; SQL text stored once
  id bigint identity PK, UNIQUE (userid, dbid, queryid, toplevel), role_name, query, first_seen_at

monitoring.statement_delta     what one statement did between the previous poll and this one
  PK (poll_id, statement_id), calls, total_exec_time_ms, rows,
  shared_blks_hit, shared_blks_read, counters_restarted
  index (statement_id, poll_id)

monitoring.last_snapshot       the readings at the last poll: raw counters, the next poll subtracts them
  PK (userid, dbid, queryid, toplevel), stats_since, calls, total_exec_time_ms, rows,
  shared_blks_hit, shared_blks_read
```

The UI identifies a statement by the surrogate `statement.id`: `queryid` is a 64-bit hash and
loses precision as a JSON number in JavaScript. The tables are created by `postgres`, so the
brief's `supabase-expose-monitoring.sql` works as written.

Alternatives considered (no poll table, text on every row, last snapshot in memory, raw totals
with deltas at read time, deltas in SQL) and why they were rejected:
[ADR 0002](adr/0002-monitoring-tables.md).

## 5. Read side — Decided 2026-12-04 (local-first, [ADR 0006](adr/0006-read-side-local-first.md))

One SQL function, `monitoring.feed(after)`, called through Supabase's Data API with the
publishable key. It returns one JSON document: the database's `now`, the time of the last poll,
and the polls after the cursor within the last hour, with their deltas and the statements they
refer to. The page holds the last hour itself and derives everything it shows from that copy.

- **First load:** `feed()` returns the whole hour (measured: 193 polls, 758 deltas, 55 kB,
  15 kB compressed). **Refresh:** `feed(after = newest polled_at held)` returns only the new
  poll (about 3 kB). One request per refresh; none for a window switch, a sort or a row click.
- **The cursor is the poll time**, passed back exactly as received, so it stays valid if the
  tables are emptied and ids start again.
- **The rules live in the browser as pure functions** (`ui/src/derive.ts`), with the same tests
  the SQL had: mean = total / calls (never a mean of interval means); only intervals that lie
  fully inside the window; a statement that did not run is 0, a poll without an interval is a gap;
  calls are shown per minute, because an interval is longer after a failed poll.
- **The database clock decides** windows and staleness; the browser only counts the seconds
  since its last fetch.

Limit: the payload grows with the number of different statements active per interval. Fine to a
few hundred; beyond that the server must aggregate and bound the data (ADR 0006).

## 6. Collector — Decided 2026-12-04

Java 21, plain Java, pgjdbc, Maven wrapper. The collector is a loop, one read, one
transaction and a pure function; a framework would add more than it saves.

| File | Job |
|---|---|
| `Main` | read config, then loop on the main thread: poll, sleep one interval |
| `Config` | `DATABASE_URL` (the `postgresql://` form `load.js` uses, converted to a JDBC URL and properties), `POLL_INTERVAL_SECONDS` (15), `IGNORED_ROLES` |
| `StatementKey`, `Counters`, `Reading`, `StatementDelta` | records |
| `DeltaCalculator` | the table in §1 |
| `StatStatementsReader` | the one SELECT on `pg_stat_statements` |
| `MonitoringStore` | previous poll, last snapshot, writes |
| `Collector` | `pollOnce()`: the transaction in §2; holds the cache of the last committed poll |

One thread, so no shared mutable state. Sleeping a full interval after each poll (fixed delay,
not fixed rate): a slow poll is never followed at once by another on a database that is already
struggling. A failed poll is logged and the loop goes on; it also closes the connection, and the
next poll opens a new one. No graceful shutdown: a poll is one transaction, so stopping at any
moment is safe. Extras removed and kept, and why: [ADR 0004](adr/0004-collector-extras-earn-their-place.md).

## 7. UI — Decided 2026-12-04

React + TypeScript + Vite, `@supabase/postgrest-js`, TanStack Query, our own SVG chart. One page,
for an on-call engineer at 3 AM. Built for responsiveness: after the first load no interaction
waits for the network (§5).

| File (`ui/src`) | Job |
|---|---|
| `api.ts` | the one call, `feed` |
| `store.ts` | `merge(store, feed)`: the last hour, held in the browser; pure |
| `derive.ts` | `topQueries`, `series`: the page's numbers, pure functions of the store |
| `App.tsx` | one query that fetches and merges; window, sort and selection are local state |
| `TopQueriesTable.tsx`, `QueryDetail.tsx` | the table and the selected query |
| `Chart.tsx`, `chartGeometry.ts` | a line or bar chart as plain SVG; one slot per poll, so charts align |
| `CollectorStatus.tsx` | the age of the data, counting every second; the only part on a timer |

- **Header:** window selector 5 / 15 / 60 min (default 15), auto-refresh toggle, refresh
  button, "last collected 12 s ago", counting every second. Over a minute it becomes a warning
  that names the cause: the collector has not reported, or the page has not refreshed (auto-refresh
  off, or the network failing). Stale data that looks fresh is the worst state a monitor can be in.
- **Top queries table:** SQL (monospace, wrapped, clamped to three lines), total time with its
  share of database time, calls, mean, rows per call, blocks per call. Sortable by total
  (default), mean and calls; header buttons with `aria-sort`; rows reachable by keyboard.
  Many blocks for few rows is the missing-index signal (`load.js regress` shows it).
- **Row click:** the row expands in place: its SQL is shown in full, and under it two stacked
  charts over the same polls, mean latency (line) and calls per minute in each interval (bars);
  hovering one shows the value in both. A second click closes it.
- **States:** loading, an error line with a retry (the table stays if data is already held),
  empty with the reason (no activity in the window, or the collector is not reporting).
- **Bonus (one):** the window selector with auto-refresh.

Tests: Vitest for the pure functions (derive, store, chart geometry, sorting, formatting). No
component test; that would be a second bonus.

## 8. Verified on the real server — 2026-12-04

Supabase free tier, West EU (Ireland), session pooler.

| Fact | Result |
|---|---|
| PostgreSQL version | 17.12; `pg_stat_statements` 1.11 in schema `extensions`, `stats_since` present |
| Settings | `max` 5000, `track` top, `track_utility` on, `save` on |
| `postgres` | not a superuser; holds `pg_monitor` with admin option and USAGE on `extensions` with grant option; may run `pg_stat_statements_reset()` |
| `mdm_collector` | created, `pg_monitor` and USAGE on `extensions` granted, `statement_timeout` 10 s set on the role; connects through the pooler as `mdm_collector.<project-ref>`; sees other roles' `queryid` and text |
| Roles in `pg_stat_statements` on an idle project | Supabase's own services (`supabase_auth_admin`, `supabase_storage_admin`, `supabase_admin`), `authenticator`, `pgbouncer` (the pooler's auth lookup), `postgres` |

Verified in phase 5, through the Data API with the publishable key (Supabase's new name for the
anon key; legacy anon keys are retired in 2027):

| Fact | Result |
|---|---|
| Exposing `monitoring` | Data API settings, "Exposed schemas"; the first save did not stick, check it after saving |
| `monitoring.feed` | callable as `anon` (`POST /rest/v1/rpc/feed` with `Content-Profile: monitoring`): first load 55 kB (15 kB compressed), a refresh about 3 kB |
| Writes as `anon` | refused: `permission denied for table poll` |
| The shop's tables | readable by `anon` by grant, but Supabase enabled row-level security on them without policies, so `anon` sees no rows |
| Max rows | the Data API returns at most 1000 rows per call; `feed` returns one JSON document, so the limit does not apply |
| Floats through the pooler | Supavisor drops pgjdbc's `extra_float_digits` request, so the session prints floats rounded to 15 digits, while pgjdbc reads its reused queries in exact binary after five executions. Idle statements then looked as if their total time went down, and were counted again in full every poll. Fixed twice over: the restart guard compares whole numbers only, and the collector sets `extra_float_digits = 3` itself. `CollectorIT` reproduces the pooler with `-c extra_float_digits=0`. |

## 9. Left out on purpose

Fetching query text only for new entries (measured: 0.4 ms per poll at this size, ADR 0007);
percentiles (the view has only mean and stddev, and a mean hides the tail); plan capture and
plan-change detection (buffers per call is the cheap proxy shown today); a sessions view from
`pg_stat_activity`; an advisory lock per poll for deployments that can run two collectors;
at scale, publishing the readings to a log and running the diff as a keyed
consumer.
