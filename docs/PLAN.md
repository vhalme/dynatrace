# Plan

Budget: about 4 hours of build, as the brief asks; review and README on top.

## Phases

| # | What | State |
|---|---|---|
| 0 | Repo set up: brief, design, plan | done |
| 1 | Supabase project; `node load.js check`, `seed`; verify the facts listed in DESIGN.md §8 on the real server; JDK 21 | done 2026-12-04 |
| 2 | DESIGN.md updated with what phase 1 found; ADRs for the delta rule, exclusion by role, tables, read functions | open |
| 3 | `db/monitoring.sql`; collector records, `DeltaCalculator`, unit tests | open |
| 4 | Reader, store, `Collector`, `Main`; Testcontainers integration test | open |
| 5 | Read functions and grants; UI: table, detail with charts, states, window selector with auto-refresh | open |
| 6 | Manual scenarios with `load.js run`, `regress`, `heal`, `reset`; screenshots | open |
| 7 | README: run, provider, decisions, use cases with verification, AI use (from AI-LOG), next steps | open |
| 8 | Review pass: fresh clone runs from the README; no secrets in `git log -p` | open |

## Brief checklist (BRIEF.md)

- [ ] Poll every N s, configurable, default 15 s
- [ ] Per-interval deltas, not totals
- [ ] Correct on counter reset (restart, idle suspend, manual reset)
- [ ] Correct for a statement seen for the first time
- [ ] Collector's own queries ignored
- [ ] Results in `monitoring` schema, own table design
- [ ] UI reads `monitoring` (Supabase `supabase-js`, public key from config)
- [ ] Top queries, last 15 min, sortable by total, mean, calls; long SQL readable
- [ ] Row click: chart of mean latency and calls per interval
- [ ] Loading, empty, error states; refresh button
- [ ] At most one bonus (window selector 5 / 15 / 60 min with auto-refresh)
- [ ] Tests: normal interval, counter reset, first-seen statement
- [ ] README: 3-5 user stories, each with how it was verified
- [ ] README: AI tools, what for, one real case where AI was wrong and how it was noticed
- [ ] README: how to run, provider, decisions and trade-offs (delta, reset, tables), next steps
- [ ] No passwords or keys in the repo
- [ ] Database kept available; dev environment ready

## Verification (end to end)

- `./mvnw test` green without Docker; `./mvnw verify` green with Docker.
- With `load.js run`: the weekly report and the order-total query lead by total time; the
  customer lookup leads by calls; no statement of the collector or the API roles appears.
- `load.js regress`: the "orders by customer" query's mean and buffers per call step up within
  two polls; `heal`: they return.
- `load.js reset` mid-run: no spike and no negative value in the next interval; rows flagged.
- Collector stopped for five minutes: the page warns, the chart shows a gap, no spike after.
- A second collector logs that it skipped; no doubled interval.
- `npm test` and `npm run build` clean; the page is usable with the keyboard only.
