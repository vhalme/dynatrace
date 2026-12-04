# 0006 Read side: local-first, the browser holds the last hour

Status: accepted, 2026-12-04. Supersedes [ADR 0005](0005-read-side-as-sql-functions.md).

## Context

The first version of the page asked the database on every interaction: three SQL functions
(ADR 0005) aggregated one window per call, so a window switch or a row click was a round trip
of 100-250 ms, each 15-second refresh made three requests, and a chart library was 85% of the
JavaScript. The page is for an engineer under pressure; the direction for this pass was
responsiveness first, without verbose or complicated code.

The fact that decides it: **one hour of this data is small.** Measured on the running system
(about 12 different statements active per 15-second interval): 193 polls and 758 deltas are
55 kB of JSON, 15 kB compressed.

## Decision

Choose by data size. At this size the network is the only slow thing, so take it out of the
interactions:

- **Ship the hour once, then only what is new.** One function, `monitoring.feed(after)`, returns
  the polls after a cursor with their deltas. First load: the hour. Each refresh: the one new poll.
- **Hold it in the browser and derive everything locally.** `store.ts` merges a feed into the
  held hour; `derive.ts` computes the table and the charts from it as pure functions. Window,
  sort and row selection are local state and never touch the network.
- **Draw the charts ourselves**: plain SVG from a pure geometry function, about 100 lines, in
  place of a chart library.
- **The database clock stays in charge**: windows and staleness use the `now` the feed returns;
  the browser only counts seconds since its last fetch.

| | Before (ADR 0005) | After |
|---|---|---|
| Window switch, row click | 1 request each | 0 requests |
| Requests per refresh | 3 | 1 (about 3 kB) |
| First load of data | 2 requests | 1 request, 15 kB compressed, 0.26 s |
| JavaScript, compressed | 262 kB | 87 kB |
| "Last collected" | updated on refresh | counts every second, also with auto-refresh off |
| A failed refresh | the table is replaced by an error | the table stays, with an error line |

The numbers the page shows are unchanged: for the same instant, the top six rows of the local
derivation and of the old `top_queries` function were identical.

## What moved, and why that is safe

The window arithmetic (mean = total / calls, only intervals inside the window, 0 versus gap,
calls per minute) moved from SQL to TypeScript. ADR 0005 argued for keeping it next to the data
and its tests. It is still tested the same way: the cases of the removed `ReadFunctionsIT` are
now `derive.test.ts`, each checked to fail when its rule is broken, and they run in
milliseconds without a database.

## Limits

- The payload grows with the number of **different statements active per interval** times 240
  polls an hour, not with traffic. About 12 here; fine to a few hundred (a large single
  application: roughly 70,000 delta rows, a few hundred kB compressed). With thousands of active
  statements, or many databases, this design stops: the server must aggregate and send a bounded
  top N, which is ADR 0005's design. The store and the derivations would stay; the feed would
  carry aggregated rows.
- One hour is held. A longer history needs server-side buckets.
- One collector per database: the cursor assumes polls arrive in time order.

## Deliberately not added

Each would be added when a measurement asks for it:

| Not added | When it would be |
|---|---|
| Row virtualisation | hundreds of visible rows; the table has tens, and a full re-render is under a millisecond |
| Memoised rows | the same |
| A state library | more than one piece of shared state; there is one store, held by the query cache |
| Web worker for the derivations | deriving takes over a frame; it is a pass over a few thousand rows |
| Canvas charts | thousands of points per chart; there are at most 240 |

## Alternatives considered

- **Keep the SQL functions and prefetch** (all three windows on refresh, a row's chart on hover).
  Scales further and is about 20 lines, but makes 5-6 requests per refresh, puts more load on the
  monitored database, and a first click without hover still waits.
- **A lazily loaded chart library.** The table would paint first, but the download and the
  black box stay.
