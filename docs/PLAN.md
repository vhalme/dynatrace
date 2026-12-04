# Plan

Budget: about 4 hours of build, as the brief asks; review and README on top.

## Phases

| # | What | State |
|---|---|---|
| 0 | Repo set up: brief, design, plan | done |
| 1 | Supabase project; `node load.js check`, `seed`; verify the facts listed in DESIGN.md §8 on the real server; JDK 21 | done 2026-12-04 |
| 2 | DESIGN.md updated with what phase 1 found; ADRs for the tables, restart intervals, collector extras | done 2026-12-04 |
| 3 | `db/monitoring.sql`; collector records, `DeltaCalculator`, unit tests | done 2026-12-04 |
| 4 | Reader, store, `Collector`, `Main` (PR #1); Testcontainers integration test | done 2026-12-04 |
| 5 | Read functions and grants (PR #3); UI: table, detail with charts, states, window selector with auto-refresh | done 2026-12-04 |
| 5b | Collector writes only what changed (ADR 0007); simulation test of the delta rule | done 2026-12-04 |
| 6 | Manual scenarios with `load.js run`, `regress`, `heal`, `reset`, collector stopped; screenshots in `docs/img/` | done 2026-12-04 |
| 7 | README: run, provider, decisions, use cases with verification, AI use (from AI-LOG), next steps | done 2026-12-04 |
| 8 | Review pass: fresh clone runs from the README; no secrets in `git log -p` | done 2026-12-04 |

## Brief checklist (BRIEF.md)

- [x] Poll every N s, configurable, default 15 s
- [x] Per-interval deltas, not totals
- [x] Correct on counter reset (restart, idle suspend, manual reset)
- [x] Correct for a statement seen for the first time
- [x] Collector's own queries ignored
- [x] Results in `monitoring` schema, own table design
- [x] UI reads `monitoring` (Supabase Data API with `postgrest-js`, the part of `supabase-js` that calls it; public key from config)
- [x] Top queries, last 15 min, sortable by total, mean, calls; long SQL readable
- [x] Row click: chart of mean latency and calls per interval
- [x] Loading, empty, error states; refresh button
- [x] At most one bonus (window selector 5 / 15 / 60 min with auto-refresh)
- [x] Tests: normal interval, counter reset, first-seen statement
- [x] README: 3-5 user stories, each with how it was verified
- [x] README: AI tools, what for, one real case where AI was wrong and how it was noticed
- [x] README: how to run, provider, decisions and trade-offs (delta, reset, tables), next steps
- [x] No passwords or keys in the repo
- [ ] Database kept available; dev environment ready

## Verification (end to end)

- `./mvnw test` green without Docker; `./mvnw verify` green with Docker.
- With `load.js run`: the weekly report and the order-total query lead by total time; the
  customer lookup leads by calls; no statement of the collector or the API roles appears.
- `load.js regress`: the "orders by customer" query's mean and buffers per call step up within
  two polls; `heal`: they return.
- `load.js reset` mid-run: no spike and no negative value in the next interval; rows flagged.
- Collector stopped for five minutes: the page warns, the chart shows a gap, no spike after.
- `npm test` and `npm run build` clean; the page is usable with the keyboard only.
