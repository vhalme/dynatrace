package mdm.collector;

/** One entry read from pg_stat_statements: its counters, and what the UI needs to show it. */
public record ObservedStatement(Reading reading, String roleName, String query) {
}
