package mdm.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The delta rule against thousands of random histories of a small pg_stat_statements model:
 * calls, resets of everything, evictions of one entry, polls, and polls after a long gap. Next to
 * the model, the truth is kept by hand: the calls each statement made since the last poll that are
 * still in its entry (a reset destroys them at the source). After every poll the real
 * DeltaCalculator's result is compared with that truth. A failure names the seed and the history.
 */
class DeltaRuleSimulationTest {

    private static final int STATEMENTS = 4;
    private static final Duration MAX_INTERVAL = Duration.ofSeconds(150);

    /** One pg_stat_statements entry. Calls finish when recorded; a new entry's first call may have started earlier. */
    private static final class Entry {
        final Instant statsSince;
        long calls;
        double totalMs;

        Entry(Instant statsSince) {
            this.statsSince = statsSince;
        }
    }

    @Test
    void withStatsSince_storedCallsEqualTheTruth_exactly() {
        simulate(true);
    }

    @Test
    void withoutStatsSince_storedCallsEqualTheTruth_exceptAfterAResetPastTheOldCount() {
        simulate(false); // PostgreSQL 14-16: then only a lower bound, the documented limit
    }

    private static void simulate(boolean hasStatsSince) {
        for (long seed = 1; seed <= 2000; seed++) {
            Random random = new Random(seed);
            List<String> history = new ArrayList<>();
            Map<Integer, Entry> entries = new HashMap<>(); // the model of pg_stat_statements
            long[] truth = new long[STATEMENTS]; // calls since the last poll, still in the entry
            boolean[] recreated = new boolean[STATEMENTS]; // entry in the last snapshot was destroyed since
            Instant[] removedAt = new Instant[STATEMENTS];
            Map<StatementKey, Reading> snapshot = Map.of();
            Instant previousPollAt = null;
            Instant now = Instant.parse("2026-12-04T10:00:00Z");
            DeltaCalculator calculator = new DeltaCalculator(MAX_INTERVAL);

            for (int step = 0; step < 300; step++) {
                int event = random.nextInt(100);
                int s = random.nextInt(STATEMENTS);
                now = now.plusMillis(200 + random.nextInt(2000));
                if (event < 70) {
                    // A call finishes. A new entry's first call may have started up to 30 s earlier,
                    // possibly before the last poll: invisible until now, stats_since at its start.
                    Instant started = now.minusMillis(random.nextInt(30_000));
                    Instant earliest = removedAt[s] == null ? Instant.MIN : removedAt[s].plusMillis(1);
                    Entry entry = entries.computeIfAbsent(s, k -> new Entry(started.isBefore(earliest) ? earliest : started));
                    entry.calls++;
                    entry.totalMs += 0.1 + random.nextDouble() * 50;
                    truth[s]++;
                    history.add("call s" + s);
                } else if (event < 72) {
                    for (int k = 0; k < STATEMENTS; k++) {
                        destroy(k, entries, truth, recreated, removedAt, snapshot, now);
                    }
                    history.add("reset all");
                } else if (event < 76) {
                    destroy(s, entries, truth, recreated, removedAt, snapshot, now);
                    history.add("evict s" + s);
                } else {
                    if (event >= 98) {
                        now = now.plus(MAX_INTERVAL).plusSeconds(1); // the collector was down
                    }
                    List<Reading> readings = entries.entrySet().stream()
                            .map(e -> new Reading(key(e.getKey()), hasStatsSince ? e.getValue().statsSince : null,
                                    new Counters(e.getValue().calls, e.getValue().totalMs, e.getValue().calls,
                                            e.getValue().calls * 3, 0)))
                            .toList();
                    Map<StatementKey, StatementDelta> stored = calculator.diff(previousPollAt, now, snapshot, readings)
                            .stream().collect(Collectors.toMap(StatementDelta::key, Function.identity()));
                    boolean countsDeltas = calculator.intervalStart(previousPollAt, now) != null;
                    history.add((countsDeltas ? "poll" : "poll, no deltas") + " -> " + stored.values());
                    String context = "seed " + seed + ", history: " + history;

                    for (int k = 0; k < STATEMENTS; k++) {
                        StatementDelta delta = stored.get(key(k));
                        long calls = delta == null ? 0 : delta.delta().calls();
                        long expected = countsDeltas ? truth[k] : 0;
                        assertTrue(calls >= 0, context);
                        if (hasStatsSince) {
                            assertEquals(expected, calls, "s" + k + " calls; " + context);
                            if (delta != null) {
                                assertEquals(recreated[k], delta.countersRestarted(), "s" + k + " flag; " + context);
                            }
                        } else if (recreated[k] && entries.containsKey(k) && snapshot.containsKey(key(k))
                                && entries.get(k).calls >= snapshot.get(key(k)).counters().calls()) {
                            // Re-created and already past its old count: invisible without stats_since.
                            assertTrue(calls <= expected, "s" + k + " stored " + calls + " > " + expected + "; " + context);
                        } else {
                            assertEquals(expected, calls, "s" + k + " calls, no stats_since; " + context);
                        }
                        truth[k] = 0;
                        recreated[k] = false;
                    }
                    snapshot = readings.stream().collect(Collectors.toMap(Reading::key, Function.identity()));
                    previousPollAt = now;
                }
            }
        }
    }

    /** A reset or an eviction: the entry and the calls it held since the last poll are gone. */
    private static void destroy(int s, Map<Integer, Entry> entries, long[] truth, boolean[] recreated,
                                Instant[] removedAt, Map<StatementKey, Reading> snapshot, Instant now) {
        if (entries.remove(s) != null) {
            truth[s] = 0;
            removedAt[s] = now;
            recreated[s] = snapshot.containsKey(key(s));
        }
    }

    private static StatementKey key(int s) {
        return new StatementKey(10, 5, 1000 + s, true);
    }
}
