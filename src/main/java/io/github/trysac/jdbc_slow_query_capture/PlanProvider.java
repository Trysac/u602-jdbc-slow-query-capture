package io.github.trysac.jdbc_slow_query_capture;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Provides execution plans for slow queries. Implementations should execute a plan query (e.g.
 * {@code EXPLAIN <sql>}) on the given connection (which is a separate connection from the one used
 * for the original query) and return the plan as a string. If the plan cannot be obtained, throwing
 * an exception results in an empty plan in the {@link SlowQuery}.
 */
@FunctionalInterface
public interface PlanProvider {
  /**
   * Returns the execution plan for the given SQL.
   *
   * @param connection a separate connection, never null
   * @param sql the SQL text (may be truncated)
   * @return the plan text
   * @throws SQLException if the plan query fails
   */
  String getPlan(Connection connection, String sql) throws SQLException;
}
