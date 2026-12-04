package mdm.collector;

/**
 * Identity of one pg_stat_statements entry. The same query text run by two roles, or run both
 * at top level and inside a function, is a separate entry with its own counters.
 */
public record StatementKey(long userId, long dbId, long queryId, boolean topLevel) {
}
