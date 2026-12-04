package mdm.collector;

/**
 * The cumulative counters of one entry that can be turned into per-interval values.
 * min/max/stddev are deliberately absent: they cover the entry's whole life, not an interval.
 */
public record Counters(long calls, double totalExecTimeMs, long rows, long sharedBlksHit, long sharedBlksRead) {

    /**
     * True if any whole-number counter went down, which cumulative counters only do when they
     * restarted. Total time is left out: it is a float, and the same value can read back a hair
     * lower (printed as text rounded to 15 digits, then read exactly in binary). A real restart
     * lowers calls anyway, unless calls grew past the old value, which stats_since catches.
     */
    public boolean anyLowerThan(Counters earlier) {
        return calls < earlier.calls
                || rows < earlier.rows
                || sharedBlksHit < earlier.sharedBlksHit
                || sharedBlksRead < earlier.sharedBlksRead;
    }

    public Counters minus(Counters earlier) {
        return new Counters(
                calls - earlier.calls,
                totalExecTimeMs - earlier.totalExecTimeMs,
                rows - earlier.rows,
                sharedBlksHit - earlier.sharedBlksHit,
                sharedBlksRead - earlier.sharedBlksRead);
    }
}
