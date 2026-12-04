# 0003 Intervals with a counter restart: store the lower bound and flag it

Status: accepted, 2026-12-04

## Context

A statement's counters in `pg_stat_statements` can start again from zero between two polls: a
manual `pg_stat_statements_reset()`, a crash or a restart that loses the statistics, an idle
suspend on some providers, or eviction when the view is full. The brief requires the numbers to
stay correct when this happens.

After a restart, `pg_stat_statements` has deleted the old entry and started a new one. The new
entry's counters are exactly its activity since it was created, all inside the interval. The old
entry's activity between the previous poll and the restart is gone before any poll can read it.
So the true value for that interval cannot be known: what can be observed is somewhere between 0
(restart just before the poll) and the true value (restart just after the previous poll).

## Decision

Store the new entry's counters as the interval's delta, and mark the row with
`statement_delta.counters_restarted = true`.

- The value is never negative or inflated, and as close to the truth as anything observable.
- One such interval in a 15-minute window (60 intervals) changes the window's total by at most
  about 1/60, and only for windows that contain it.
- The flag keeps these rows identifiable, so they can be marked on the chart, excluded from a
  calculation where a partial value would mislead, or counted (frequent restarts of single
  statements mean `pg_stat_statements.max` is too small). None of that is built now.

## Alternatives considered

- **Skip the statement's delta for that interval.** The poll still exists, so a missing row reads
  as "0 calls" for a statement that ran. Worse than a lower bound, and it loses all of the
  interval instead of part of it.
- **Store the value without the flag.** Simplest, and the numbers are the same, but the rows that
  are lower bounds can no longer be found.
- **Skip the whole poll as a gap when everything was reset** (`pg_stat_statements_info.stats_reset`
  changed). Honest about the unknown, but a second mechanism for a rare event, and it loses the
  interval's observable activity for every statement. Single-statement restarts would still need
  this decision.
- **Estimate the missing part.** That is inventing data; a monitor must not.

## Consequences

- The README states the limitation: the interval with a restart is a lower bound.
- Restart detection stays in `DeltaCalculator` (`stats_since` moved, or a whole-number counter went down), with
  a test for each signal that also asserts the flag.
