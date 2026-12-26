/**
 * JDBC slow query capture library. Wraps a {@link javax.sql.DataSource} to time statements and
 * capture slow queries with duration, SQL, caller, parameter count and optional execution plan.
 *
 * <p>The primary entry point is {@link SlowQueryDataSource}, created via its builder. Use {@link
 * PlanProvider} to obtain execution plans, and {@link SlowQueryListener} to react to captured slow
 * queries.
 */
package io.github.trysac.jdbc_slow_query_capture;
