# AI log

Real cases only, recorded when they happen. The README's "where the AI was wrong" example is
taken from here.

| Date | Tool | What it produced | What was wrong | How it was noticed | Fix |
|---|---|---|---|---|---|
| 2026-12-04 | Claude Code (Fable 5.2) | Table names for the monitoring schema: `snapshot` (poll times), `statement_interval` (per-statement deltas), `baseline` (raw counters from the last poll) | The names did not say what the tables hold. `snapshot` held no values; the table that is the snapshot of `pg_stat_statements` was called `baseline`, which reads as a long-term normal value, and I misread it as "the latest values" with no obvious purpose | Reviewing the committed schema: I could not explain how `baseline` and `statement_interval` relate without asking several questions | Renamed to `poll`, `statement_delta`, `last_snapshot`, matching the Java names; reason recorded in ADR 0002 |
