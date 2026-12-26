package io.github.trysac.jdbc_slow_query_capture;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Provides execution plans for slow queries. Implementations should execute a plan query (e.g.
 * {@code EXPLAIN <sql>}) on the given connection (which is a separate connection from the one used
 * for the original query) and return the plan as a string. If the plan cannot be obtained, throwing
 * an exception results in an empty plan in the {@link SlowQuery}. It is only called for a single
 * {@code select} or {@code with} query, never for other statements or batches.
 */
@FunctionalInterface
public interface PlanProvider {
  /**
   * Returns the execution plan for the given SQL.
   *
   * @param connection a separate connection, never null
   * @param sql the full SQL text
   * @return the plan text
   * @throws SQLException if the plan query fails
   */
  String getPlan(Connection connection, String sql) throws SQLException;
}
