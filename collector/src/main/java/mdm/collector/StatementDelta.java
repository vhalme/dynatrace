package mdm.collector;

/**
 * What one entry did between two polls.
 *
 * @param countersRestarted the entry was reset or re-created inside the interval, so the delta is
 *                          its counters since then: activity before the restart is lost, and the
 *                          value is a lower bound
 */
public record StatementDelta(StatementKey key, Counters delta, boolean countersRestarted) {
}
