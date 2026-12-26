package io.github.trysac.jdbc_slow_query_capture;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Immutable snapshot of a slow JDBC query. Contains the SQL (possibly truncated), execution
 * duration, the application frame that issued the query, the number of parameters, optionally the
 * parameter values, and the execution plan (if a {@link PlanProvider} was configured and
 * succeeded).
 *
 * <p>SQL is truncated to a configurable maximum length (default {@value #DEFAULT_MAX_SQL_LENGTH})
 * with a trailing ellipsis. Parameter values are omitted unless {@code withParameters} was enabled
 * on the builder.
 */
public final class SlowQuery {

  /** Default maximum length of the stored SQL string. */
  public static final int DEFAULT_MAX_SQL_LENGTH = 10_000;

  private final String sql;
  private final Duration duration;
  private final String caller;
  private final int parameterCount;
  private final List<Object> parameters;
  private final String plan;

  private SlowQuery(
      String sql,
      Duration duration,
      String caller,
      int parameterCount,
      List<Object> parameters,
      String plan) {
    this.sql = Objects.requireNonNull(sql, "sql");
    this.duration = Objects.requireNonNull(duration, "duration");
    this.caller = Objects.requireNonNull(caller, "caller");
    this.parameterCount = parameterCount;
    this.parameters =
        parameters == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(parameters));
    this.plan = plan == null ? "" : plan;
  }

  static SlowQuery create(
      String sql,
      Duration duration,
      String caller,
      int parameterCount,
      List<Object> parameters,
      String plan,
      int maxSqlLength) {
    String truncatedSql = truncateSql(sql, maxSqlLength);
    return new SlowQuery(truncatedSql, duration, caller, parameterCount, parameters, plan);
  }

  private static String truncateSql(String sql, int maxLength) {
    if (sql.length() <= maxLength) {
      return sql;
    }
    if (maxLength < 3) {
      return sql.substring(0, maxLength);
    }
    return sql.substring(0, maxLength - 3) + "...";
  }

  /**
   * Returns the SQL text of the slow query, may be truncated.
   *
   * @return the SQL text
   */
  public String sql() {
    return sql;
  }

  /**
   * Returns the execution duration.
   *
   * @return the duration
   */
  public Duration duration() {
    return duration;
  }

  /**
   * Returns the application caller in {@code Class.method(File.java:line)} format.
   *
   * @return the caller string
   */
  public String caller() {
    return caller;
  }

  /**
   * Returns the number of parameters bound to the statement.
   *
   * @return the parameter count
   */
  public int parameterCount() {
    return parameterCount;
  }

  /**
   * Returns the parameter values bound to the statement, in positional order. If parameter capture
   * was disabled (the default), returns an empty list.
   *
   * @return the parameter values, or an empty list
   */
  public List<Object> parameters() {
    return parameters;
  }

  /**
   * Returns the execution plan obtained from the configured {@link PlanProvider}, or an empty
   * string if no provider is configured or the provider failed.
   *
   * @return the execution plan, or an empty string
   */
  public String plan() {
    return plan;
  }
}
