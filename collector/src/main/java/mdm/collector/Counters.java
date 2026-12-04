package mdm.collector;

/**
 * The cumulative counters of one entry that can be turned into per-interval values.
 * min/max/stddev are deliberately absent: they cover the entry's whole life, not an interval.
 */
public record Counters(long calls, double totalExecTimeMs, long rows, long sharedBlksHit, long sharedBlksRead) {

    public static final Counters ZERO = new Counters(0, 0, 0, 0, 0);

    /** True if any counter went down, which cumulative counters only do when they restarted. */
    public boolean anyLowerThan(Counters earlier) {
        return calls < earlier.calls
                || totalExecTimeMs < earlier.totalExecTimeMs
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
