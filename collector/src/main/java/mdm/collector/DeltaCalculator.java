package mdm.collector;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Turns cumulative pg_stat_statements counters into per-interval deltas (DESIGN.md §1).
 * A pure function: no database, no clock, so every rule has a unit test.
 */
public final class DeltaCalculator {

    private final Duration maxInterval;

    /**
     * @param maxInterval a longer gap since the previous poll (the collector was down) produces
     *                    no deltas, only a new last snapshot: its totals would land in one interval
     *                    and show as a spike
     */
    public DeltaCalculator(Duration maxInterval) {
        this.maxInterval = maxInterval;
    }

    /**
     * @param previousPollAt when the last snapshot was read; null if there was no previous poll
     * @param now            when {@code current} was read
     * @param lastSnapshot   readings from the previous poll, by key
     * @param current        readings from this poll
     * @return one delta per entry that was called in the interval
     */
    public List<StatementDelta> diff(Instant previousPollAt, Instant now,
                                     Map<StatementKey, Reading> lastSnapshot, Collection<Reading> current) {
        if (intervalStart(previousPollAt, now) == null) {
            return List.of();
        }
        List<StatementDelta> deltas = new ArrayList<>();
        for (Reading reading : current) {
            StatementDelta delta = deltaOf(reading, lastSnapshot.get(reading.key()));
            if (delta.delta().calls() > 0) {
                deltas.add(delta);
            }
        }
        return deltas;
    }

    /**
     * The start of the interval this poll's deltas cover: the previous poll's time, or null when
     * this poll stores no deltas (no previous poll, or a gap longer than {@code maxInterval}).
     */
    public Instant intervalStart(Instant previousPollAt, Instant now) {
        if (previousPollAt == null || Duration.between(previousPollAt, now).compareTo(maxInterval) > 0) {
            return null;
        }
        return previousPollAt;
    }

    private static StatementDelta deltaOf(Reading current, Reading previous) {
        if (previous == null) {
            // First seen: created after the previous poll, so all of it happened in this interval.
            return new StatementDelta(current.key(), current.counters(), false);
        }
        if (restarted(previous, current)) {
            return new StatementDelta(current.key(), current.counters(), true);
        }
        return new StatementDelta(current.key(), current.counters().minus(previous.counters()), false);
    }

    /**
     * stats_since moves exactly when the entry was reset or re-created, even if its counters have
     * already grown past the old values. A counter going down is the only signal before PG 17,
     * and stays as a guard.
     */
    private static boolean restarted(Reading previous, Reading current) {
        boolean statsSinceMoved = previous.statsSince() != null && current.statsSince() != null
                && !Objects.equals(previous.statsSince(), current.statsSince());
        return statsSinceMoved || current.counters().anyLowerThan(previous.counters());
    }
}
