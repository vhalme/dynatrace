package mdm.collector;

import java.time.Instant;

/**
 * The counters of one entry as read at one poll. The last snapshot is the set of readings from
 * the previous poll.
 *
 * @param statsSince when the entry was created (PostgreSQL 17+); null on older versions
 */
public record Reading(StatementKey key, Instant statsSince, Counters counters) {
}
