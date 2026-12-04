package mdm.collector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** One test per rule in DESIGN.md §1, named after the mistake it prevents. */
class DeltaCalculatorTest {

    private static final Instant T0 = Instant.parse("2026-12-04T10:00:00Z");
    private static final Instant T1 = T0.plusSeconds(15);
    private static final Instant CREATED = T0.minusSeconds(3600);

    private static final StatementKey ORDERS_BY_CUSTOMER = new StatementKey(10, 5, 1111L, true);
    private static final StatementKey WEEKLY_REPORT = new StatementKey(10, 5, 2222L, true);

    private final DeltaCalculator calculator = new DeltaCalculator(Duration.ofSeconds(150));

    @Test
    void normalInterval_storesWhatHappenedBetweenPolls_notTheTotals() {
        var before = reading(ORDERS_BY_CUSTOMER, CREATED, counters(100, 50.0, 2000, 900, 100));
        var after = reading(ORDERS_BY_CUSTOMER, CREATED, counters(160, 80.0, 3200, 1500, 130));

        var delta = single(diff(T0, T1, List.of(before), List.of(after)));

        assertEquals(counters(60, 30.0, 1200, 600, 30), delta.delta());
        assertFalse(delta.countersRestarted());
    }

    @Test
    void firstPollEver_storesNoDeltas_becauseTheCountersCoverAnUnknownPeriod() {
        var lifetime = reading(ORDERS_BY_CUSTOMER, CREATED, counters(1_000_000, 90_000.0, 1, 1, 1));

        assertTrue(diff(null, T1, List.of(), List.of(lifetime)).isEmpty());
    }

    @Test
    void pollAfterLongGap_storesNoDeltas_insteadOfOneSpike() {
        var before = reading(ORDERS_BY_CUSTOMER, CREATED, counters(100, 50.0, 0, 0, 0));
        var anHourLater = reading(ORDERS_BY_CUSTOMER, CREATED, counters(50_000, 25_000.0, 0, 0, 0));

        assertTrue(diff(T0, T0.plus(Duration.ofHours(1)), List.of(before), List.of(anHourLater)).isEmpty());
    }

    @Test
    void intervalStart_isThePreviousPoll_orNoneOnFirstPollAndAfterGap() {
        assertEquals(T0, calculator.intervalStart(T0, T1));
        assertNull(calculator.intervalStart(null, T1));
        assertNull(calculator.intervalStart(T0, T0.plus(Duration.ofHours(1))));
    }

    @Test
    void firstSeenStatement_countsAllItsActivity_notDropped() {
        var before = reading(ORDERS_BY_CUSTOMER, CREATED, counters(100, 50.0, 0, 0, 0));
        var newStatement = reading(WEEKLY_REPORT, T0.plusSeconds(5), counters(3, 2400.0, 15, 10, 50_000));

        var deltas = byKey(diff(T0, T1, List.of(before), List.of(before, newStatement)));

        assertEquals(counters(3, 2400.0, 15, 10, 50_000), deltas.get(WEEKLY_REPORT).delta());
        assertFalse(deltas.get(WEEKLY_REPORT).countersRestarted());
    }

    @Test
    void resetDetectedByStatsSince_evenWhenTheCounterGrewPastItsOldValue() {
        // Reset inside the interval, then more calls than before: "current < previous" sees
        // nothing and would store 250 - 200 = 50 instead of 250.
        var before = reading(ORDERS_BY_CUSTOMER, CREATED, counters(200, 100.0, 0, 0, 0));
        var afterReset = reading(ORDERS_BY_CUSTOMER, T0.plusSeconds(3), counters(250, 120.0, 0, 0, 0));

        var delta = single(diff(T0, T1, List.of(before), List.of(afterReset)));

        assertEquals(counters(250, 120.0, 0, 0, 0), delta.delta());
        assertTrue(delta.countersRestarted());
    }

    @Test
    void resetDetectedByLowerCounters_whenStatsSinceIsUnavailable() {
        // PostgreSQL 14-16 have no stats_since.
        var before = reading(ORDERS_BY_CUSTOMER, null, counters(200, 100.0, 0, 0, 0));
        var afterReset = reading(ORDERS_BY_CUSTOMER, null, counters(7, 3.5, 0, 0, 0));

        var delta = single(diff(T0, T1, List.of(before), List.of(afterReset)));

        assertEquals(counters(7, 3.5, 0, 0, 0), delta.delta());
        assertTrue(delta.countersRestarted());
    }

    @Test
    void resetDetectedByLowerCounters_evenIfStatsSinceDidNotMove() {
        // Guard: should not happen on PG 17, but a negative delta must never be stored.
        var before = reading(ORDERS_BY_CUSTOMER, CREATED, counters(200, 100.0, 0, 0, 0));
        var lower = reading(ORDERS_BY_CUSTOMER, CREATED, counters(7, 3.5, 0, 0, 0));

        var delta = single(diff(T0, T1, List.of(before), List.of(lower)));

        assertEquals(counters(7, 3.5, 0, 0, 0), delta.delta());
        assertTrue(delta.countersRestarted());
    }

    @Test
    void totalTimeReadBackSlightlyLower_isNotARestart() {
        // The same total, once printed as text rounded to 15 digits and once read exactly in binary.
        var snapshot = reading(ORDERS_BY_CUSTOMER, CREATED, counters(30, 1.776041, 0, 0, 0));
        var unchanged = reading(ORDERS_BY_CUSTOMER, CREATED, counters(30, 1.7760409999999998, 0, 0, 0));
        var oneMoreCall = reading(ORDERS_BY_CUSTOMER, CREATED, counters(31, 2.2760409999999998, 0, 0, 0));

        assertTrue(diff(T0, T1, List.of(snapshot), List.of(unchanged)).isEmpty(), "idle: nothing to store");
        var delta = single(diff(T0, T1, List.of(snapshot), List.of(oneMoreCall)));
        assertEquals(1, delta.delta().calls());
        assertFalse(delta.countersRestarted());
    }

    @Test
    void resetWithNoCallsSince_storesNothing() {
        var before = reading(ORDERS_BY_CUSTOMER, CREATED, counters(200, 100.0, 0, 0, 0));
        var resetIdle = reading(ORDERS_BY_CUSTOMER, T0.plusSeconds(3), counters(0, 0, 0, 0, 0));

        assertTrue(diff(T0, T1, List.of(before), List.of(resetIdle)).isEmpty());
    }

    @Test
    void statementNotCalledInTheInterval_storesNoRow() {
        var same = reading(ORDERS_BY_CUSTOMER, CREATED, counters(100, 50.0, 0, 0, 0));

        assertTrue(diff(T0, T1, List.of(same), List.of(same)).isEmpty());
    }

    @Test
    void statementGoneFromTheView_storesNothing() {
        // Evicted or reset and not run since: nothing to attribute.
        var before = reading(ORDERS_BY_CUSTOMER, CREATED, counters(100, 50.0, 0, 0, 0));

        assertTrue(diff(T0, T1, List.of(before), List.of()).isEmpty());
    }

    @Test
    void sameQueryUnderTwoRoles_areTwoCounters_notMixed() {
        var shopRole = new StatementKey(10, 5, 1111L, true);
        var reportRole = new StatementKey(20, 5, 1111L, true);
        var shopBefore = reading(shopRole, CREATED, counters(100, 50.0, 0, 0, 0));
        var shopAfter = reading(shopRole, CREATED, counters(110, 55.0, 0, 0, 0));
        var reportAfter = reading(reportRole, T0.plusSeconds(1), counters(2, 1.0, 0, 0, 0));

        var deltas = byKey(diff(T0, T1, List.of(shopBefore), List.of(shopAfter, reportAfter)));

        assertEquals(10, deltas.get(shopRole).delta().calls());
        assertEquals(2, deltas.get(reportRole).delta().calls());
    }

    // --- helpers ---

    private List<StatementDelta> diff(Instant previousPollAt, Instant now, List<Reading> lastSnapshot, List<Reading> current) {
        Map<StatementKey, Reading> byKey = lastSnapshot.stream()
                .collect(Collectors.toMap(Reading::key, Function.identity()));
        return calculator.diff(previousPollAt, now, byKey, current);
    }

    private static Map<StatementKey, StatementDelta> byKey(List<StatementDelta> deltas) {
        return deltas.stream().collect(Collectors.toMap(StatementDelta::key, Function.identity()));
    }

    private static StatementDelta single(List<StatementDelta> deltas) {
        assertEquals(1, deltas.size(), "expected exactly one delta: " + deltas);
        return deltas.get(0);
    }

    private static Reading reading(StatementKey key, Instant statsSince, Counters counters) {
        return new Reading(key, statsSince, counters);
    }

    private static Counters counters(long calls, double totalMs, long rows, long hit, long read) {
        return new Counters(calls, totalMs, rows, hit, read);
    }
}
