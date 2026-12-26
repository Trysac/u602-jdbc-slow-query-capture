package io.github.trysac.jdbc_slow_query_capture;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.logging.Logger;
import javax.sql.DataSource;

/**
 * A {@link DataSource} wrapper that captures slow JDBC queries. It times every statement execution
 * ({@code execute}, {@code executeQuery}, {@code executeUpdate}, {@code executeBatch}) and records
 * those exceeding a configurable threshold. For each slow query, it stores the SQL, duration, the
 * application frame that issued it, parameter count (and optionally values), and optionally an
 * execution plan obtained from a {@link PlanProvider}.
 *
 * <p>Use the builder returned by {@link #wrap(DataSource)} to configure and create an instance. The
 * wrapper delegates all {@link DataSource} methods to the original, but returns wrapped {@link
 * Connection}s that time their statements.
 */
public final class SlowQueryDataSource implements DataSource {

  private static final Logger LOGGER = Logger.getLogger(SlowQueryDataSource.class.getName());

  private final DataSource delegate;
  private final Duration threshold;
  private final int maxEntries;
  private final boolean withParameters;
  private final Clock clock;
  private final PlanProvider planProvider;
  private final SlowQueryListener listener;
  private final int maxSqlLength;
  private final Deque<SlowQuery> buffer;

  private SlowQueryDataSource(Builder builder) {
    this.delegate = builder.delegate;
    this.threshold = builder.threshold;
    this.maxEntries = builder.maxEntries;
    this.withParameters = builder.withParameters;
    this.clock = builder.clock;
    this.planProvider = builder.planProvider;
    this.listener = builder.listener;
    this.maxSqlLength = builder.maxSqlLength;
    this.buffer = new ArrayDeque<>(maxEntries);
  }

  /**
   * Returns a new builder for wrapping the given {@link DataSource}.
   *
   * @param dataSource the data source to wrap
   * @return a new builder
   */
  public static Builder wrap(DataSource dataSource) {
    return new Builder(dataSource);
  }

  /**
   * Captures a slow query if its duration exceeds the threshold. Called by wrapped statements after
   * execution. This method is thread-safe.
   *
   * @param sql the SQL text (possibly truncated)
   * @param duration the execution duration
   * @param caller the application caller string
   * @param parameterCount number of parameters
   * @param parameters list of parameter values (empty if disabled)
   */
  void captureSlowQuery(
      String sql, Duration duration, String caller, int parameterCount, List<Object> parameters) {
    if (duration.compareTo(threshold) <= 0) {
      return;
    }
    String plan = "";
    if (planProvider != null) {
      try (Connection connection = delegate.getConnection()) {
        plan = planProvider.getPlan(connection, sql);
      } catch (SQLException | RuntimeException e) {
        // Plan retrieval failure must not affect the query result.
        LOGGER.fine(() -> "Failed to retrieve execution plan: " + e.getMessage());
        plan = "";
      }
    }
    SlowQuery slowQuery =
        SlowQuery.create(sql, duration, caller, parameterCount, parameters, plan, maxSqlLength);
    synchronized (buffer) {
      if (buffer.size() == maxEntries) {
        buffer.pollFirst();
      }
      buffer.addLast(slowQuery);
    }
    if (listener != null) {
      listener.onSlowQuery(slowQuery);
    }
  }

  /**
   * Returns the latest slow queries, most recent first. The list is a snapshot.
   *
   * @return an immutable snapshot of the buffered slow queries
   */
  public List<SlowQuery> slowQueries() {
    synchronized (buffer) {
      return List.copyOf(buffer);
    }
  }

  /** Returns the clock used for timing. Package-private for wrappers. */
  Clock clock() {
    return clock;
  }

  /** Returns whether parameter capture is enabled. Package-private for wrappers. */
  boolean withParameters() {
    return withParameters;
  }

  @Override
  public Connection getConnection() throws SQLException {
    return TimingHandler.wrapConnection(delegate.getConnection(), this);
  }

  @Override
  public Connection getConnection(String username, String password) throws SQLException {
    return TimingHandler.wrapConnection(delegate.getConnection(username, password), this);
  }

  @Override
  public PrintWriter getLogWriter() throws SQLException {
    return delegate.getLogWriter();
  }

  @Override
  public void setLogWriter(PrintWriter out) throws SQLException {
    delegate.setLogWriter(out);
  }

  @Override
  public void setLoginTimeout(int seconds) throws SQLException {
    delegate.setLoginTimeout(seconds);
  }

  @Override
  public int getLoginTimeout() throws SQLException {
    return delegate.getLoginTimeout();
  }

  @Override
  public java.util.logging.Logger getParentLogger()
      throws java.sql.SQLFeatureNotSupportedException {
    return delegate.getParentLogger();
  }

  @Override
  public <T> T unwrap(Class<T> iface) throws SQLException {
    if (iface.isInstance(delegate)) {
      return iface.cast(delegate);
    }
    if (iface.isInstance(this)) {
      return iface.cast(this);
    }
    return delegate.unwrap(iface);
  }

  @Override
  public boolean isWrapperFor(Class<?> iface) throws SQLException {
    if (iface.isInstance(this)) {
      return true;
    }
    return delegate.isWrapperFor(iface);
  }

  /** Builder for {@link SlowQueryDataSource}. */
  public static final class Builder {
    private final DataSource delegate;
    private Duration threshold = Duration.ofMillis(100);
    private int maxEntries = 100;
    private boolean withParameters = false;
    private Clock clock = Clock.systemUTC();
    private PlanProvider planProvider = null;
    private SlowQueryListener listener = null;
    private int maxSqlLength = SlowQuery.DEFAULT_MAX_SQL_LENGTH;

    private Builder(DataSource delegate) {
      this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    /**
     * Sets the duration threshold. Must be positive.
     *
     * @param threshold the positive duration threshold
     * @return this builder
     */
    public Builder threshold(Duration threshold) {
      this.threshold = Objects.requireNonNull(threshold, "threshold");
      if (threshold.isZero() || threshold.isNegative()) {
        throw new IllegalArgumentException("threshold must be positive");
      }
      return this;
    }

    /**
     * Sets the maximum number of slow queries to keep. Must be positive.
     *
     * @param maxEntries the positive buffer capacity
     * @return this builder
     */
    public Builder maxEntries(int maxEntries) {
      if (maxEntries <= 0) {
        throw new IllegalArgumentException("maxEntries must be positive");
      }
      this.maxEntries = maxEntries;
      return this;
    }

    /**
     * Enables capturing parameter values (disabled by default).
     *
     * @return this builder
     */
    public Builder withParameters() {
      this.withParameters = true;
      return this;
    }

    /**
     * Disables capturing parameter values.
     *
     * @return this builder
     */
    public Builder withoutParameters() {
      this.withParameters = false;
      return this;
    }

    /**
     * Sets the clock used for measuring durations.
     *
     * @param clock the clock to use for timing
     * @return this builder
     */
    public Builder clock(Clock clock) {
      this.clock = Objects.requireNonNull(clock, "clock");
      return this;
    }

    /**
     * Sets a {@link PlanProvider} to obtain execution plans for slow queries.
     *
     * @param planProvider the plan provider, may be null
     * @return this builder
     */
    public Builder planProvider(PlanProvider planProvider) {
      this.planProvider = planProvider;
      return this;
    }

    /**
     * Sets a {@link SlowQueryListener} to be notified when a slow query is captured.
     *
     * @param listener the listener, may be null
     * @return this builder
     */
    public Builder listener(SlowQueryListener listener) {
      this.listener = listener;
      return this;
    }

    /**
     * Sets the maximum length of the stored SQL string. Must be positive.
     *
     * @param maxSqlLength the positive maximum SQL length
     * @return this builder
     */
    public Builder maxSqlLength(int maxSqlLength) {
      if (maxSqlLength <= 0) {
        throw new IllegalArgumentException("maxSqlLength must be positive");
      }
      this.maxSqlLength = maxSqlLength;
      return this;
    }

    /**
     * Builds the {@link SlowQueryDataSource}.
     *
     * @return a new slow query data source
     */
    public SlowQueryDataSource build() {
      return new SlowQueryDataSource(this);
    }
  }
}
