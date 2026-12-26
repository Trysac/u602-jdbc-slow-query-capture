package io.github.trysac.jdbc_slow_query_capture;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.StringJoiner;

/**
 * A {@link PlanProvider} that executes {@code EXPLAIN} followed by the SQL on the given connection
 * and returns the result set as a string. It is designed to work with databases that support the
 * {@code EXPLAIN} statement, such as H2.
 */
public final class DefaultPlanProvider implements PlanProvider {

  /** Creates a new plan provider. */
  public DefaultPlanProvider() {}

  @Override
  public String getPlan(Connection connection, String sql) throws SQLException {
    String explainSql = "EXPLAIN " + sql;
    try (Statement statement = connection.createStatement();
        ResultSet resultSet = statement.executeQuery(explainSql)) {
      return resultSetToString(resultSet);
    }
  }

  private static String resultSetToString(ResultSet resultSet) throws SQLException {
    StringJoiner joiner = new StringJoiner(System.lineSeparator());
    int columnCount = resultSet.getMetaData().getColumnCount();
    while (resultSet.next()) {
      StringJoiner row = new StringJoiner(", ");
      for (int i = 1; i <= columnCount; i++) {
        row.add(String.valueOf(resultSet.getObject(i)));
      }
      joiner.add(row.toString());
    }
    return joiner.toString();
  }
}
