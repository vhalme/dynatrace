# 0005 Read side: SQL functions in the database, called through the Data API

Status: superseded by [ADR 0006](0006-read-side-local-first.md), 2026-12-04. Kept for the
reasoning: it describes the server-aggregated design and why it scales further.

## Context

The page shows, for a window of 5, 15 or 60 minutes, the top statements (calls, total, mean,
share of database time, rows and buffers per call) and one statement's calls and mean per poll.
That needs grouping, sums, a join of polls, deltas and statements, a window function for the
share, and "now" taken from a clock.

On Supabase the brief's route has no backend of our own: the React page reads the database
through Supabase's Data API (PostgREST) with the publishable key. From the browser,
`supabase-js` can select columns, filter, order and limit; it cannot group, sum, join several
tables freely or use window functions (aggregates are off by default in the Data API).

## Decision

The aggregation lives in the database as three SQL functions in `db/monitoring.sql`
(`top_queries`, `query_series`, `collector_status`), called from the page with
`supabase.schema('monitoring').rpc(...)`.

- The window is a parameter; the time comes from the database clock (`now()`).
- The page gets exactly the rows it shows, in one round trip.
- The number logic is in one place, next to the data, and `ReadFunctionsIT` tests it against a
  real PostgreSQL (mean is total over calls, window boundary, gap versus zero).
- The functions run with the caller's rights: the publishable key's role (`anon`) can read
  `monitoring` and execute these functions, nothing else.

## Alternatives considered

- **Aggregate in the browser.** Fetch the window's raw delta rows and sum them in TypeScript.
  It ships every row of the window to the browser, takes the window from the browser's clock, and
  puts the arithmetic most likely to be wrong (the mean over a window) in UI code, away from the
  data and its tests. The second-best choice.
- **Views.** They handle the joins, but take no parameters, so the window would again be
  filtered and aggregated in the browser.
- **Our own backend API**, for example a small Java service next to the collector. The brief's
  route for providers other than Supabase; one more service to write, run and keep available
  until the interview, for no gain here.
- **Supabase Edge Functions** (server-side TypeScript hosted by Supabase). Also a separate piece
  to write and deploy, for logic that SQL expresses directly.

## Consequences

- A new column on the page touches two places: the function's returned columns and the UI.
- Changing a function means running `db/monitoring.sql` again. Each function is dropped and
  created, because `CREATE OR REPLACE` cannot change a function's returned columns; the grants
  after them are applied again.
- The Data API returns at most 1000 rows per call; `top_queries` returns one row per active
  statement, far fewer in this setup.
