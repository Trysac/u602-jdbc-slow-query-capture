package io.github.trysac.jdbc_slow_query_capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class SlowQueryDataSourceTest {

  private static final String INSERT = "insert into item values (1)";
  private static final String INSERT_ONE = "insert into item values (?)";

  /** Work done on a connection of the wrapper. */
  @FunctionalInterface
  interface Work {
    void run(Connection connection) throws SQLException;
  }

  static {
    // H2 writes the errors of its data source to ./trace.db unless told otherwise before it loads.
    System.setProperty("h2.dataSourceTraceLevel", "0");
  }

  private JdbcDataSource original;

  @BeforeEach
  void createDatabase() throws SQLException {
    original = new JdbcDataSource();
    original.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
    try (Connection connection = original.getConnection();
        Statement statement = connection.createStatement()) {
      statement.execute("create table item (id int)");
    }
  }

  /** A clock under which each of the given executions takes that many milliseconds. */
  private static FakeClock executionsTaking(long... millis) {
    List<Instant> instants = new ArrayList<>();
    Instant now = Instant.EPOCH;
    for (long each : millis) {
      instants.add(now);
      now = now.plusMillis(each);
      instants.add(now);
    }
    return new FakeClock(instants.toArray(Instant[]::new));
  }

  private SlowQueryDataSource.Builder slowBy250() {
    return SlowQueryDataSource.wrap(original)
        .threshold(Duration.ofMillis(200))
        .clock(executionsTaking(250));
  }

  private static void run(DataSource dataSource, String sql) throws SQLException {
    try (Connection connection = dataSource.getConnection();
        Statement statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }

  private static SlowQuery only(SlowQueryDataSource dataSource) {
    assertEquals(1, dataSource.slowQueries().size());
    return dataSource.slowQueries().get(0);
  }

  /** A driver whose JDBC objects all answer through the given handler for execute methods. */
  private static DataSource stubDriver(InvocationHandler executions) {
    InvocationHandler[] self = new InvocationHandler[1];
    self[0] =
        (proxy, method, args) ->
            switch (method.getName()) {
              case "getConnection" -> implement(Connection.class, self[0]);
              case "createStatement" -> implement(Statement.class, self[0]);
              case "prepareStatement" -> implement(PreparedStatement.class, self[0]);
              case "prepareCall" -> implement(CallableStatement.class, self[0]);
              default ->
                  method.getName().startsWith("execute")
                      ? executions.invoke(proxy, method, args)
                      : null;
            };
    return implement(DataSource.class, self[0]);
  }

  private static <T> T implement(Class<T> type, InvocationHandler handler) {
    return type.cast(
        Proxy.newProxyInstance(
            SlowQueryDataSourceTest.class.getClassLoader(), new Class<?>[] {type}, handler));
  }

  // Construction

  @Test
  @DisplayName("the builder returns a DataSource")
  void builderReturnsADataSource() throws SQLException {
    DataSource dataSource = SlowQueryDataSource.wrap(original).build();
    try (Connection connection = dataSource.getConnection("", "")) {
      assertTrue(connection.isValid(1));
    }
  }

  @ParameterizedTest
  @ValueSource(longs = {0, -1})
  @DisplayName("IllegalArgumentException: threshold must be positive")
  void thresholdMustBePositive(long millis) {
    SlowQueryDataSource.Builder builder = SlowQueryDataSource.wrap(original);
    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class, () -> builder.threshold(Duration.ofMillis(millis)));
    assertEquals("threshold must be positive", error.getMessage());
  }

  @Test
  void sizesMustBePositive() {
    SlowQueryDataSource.Builder builder = SlowQueryDataSource.wrap(original);
    assertEquals(
        "maxEntries must be positive",
        assertThrows(IllegalArgumentException.class, () -> builder.maxEntries(0)).getMessage());
    assertEquals(
        "maxSqlLength must be positive",
        assertThrows(IllegalArgumentException.class, () -> builder.maxSqlLength(0)).getMessage());
  }

  // Timing

  static Stream<Arguments> executions() {
    return Stream.of(
        Arguments.of("Statement execute", INSERT, plain(s -> s.execute(INSERT))),
        Arguments.of("Statement executeQuery", "select 1", plain(s -> s.executeQuery("select 1"))),
        Arguments.of("Statement executeUpdate", INSERT, plain(s -> s.executeUpdate(INSERT))),
        Arguments.of(
            "Statement executeLargeUpdate", INSERT, plain(s -> s.executeLargeUpdate(INSERT))),
        Arguments.of(
            "Statement executeBatch",
            INSERT + "; delete from item",
            plain(
                s -> {
                  s.addBatch("delete from item where id = 9");
                  s.clearBatch();
                  s.addBatch(INSERT);
                  s.addBatch("delete from item");
                  s.executeBatch();
                })),
        Arguments.of(
            "PreparedStatement execute", INSERT_ONE, prepared(INSERT_ONE, s -> s.execute())),
        Arguments.of(
            "PreparedStatement executeQuery",
            "select id from item where id = ?",
            prepared("select id from item where id = ?", s -> s.executeQuery())),
        Arguments.of(
            "PreparedStatement executeUpdate",
            INSERT_ONE,
            prepared(INSERT_ONE, s -> s.executeUpdate())),
        Arguments.of(
            "PreparedStatement executeLargeUpdate",
            INSERT_ONE,
            prepared(INSERT_ONE, s -> s.executeLargeUpdate())),
        Arguments.of(
            "PreparedStatement executeBatch",
            INSERT_ONE,
            prepared(
                INSERT_ONE,
                s -> {
                  s.addBatch();
                  s.executeBatch();
                })),
        Arguments.of("CallableStatement execute", INSERT_ONE, called(INSERT_ONE, s -> s.execute())),
        Arguments.of(
            "CallableStatement executeQuery",
            "call cast(? as int)",
            called("call cast(? as int)", s -> s.executeQuery())),
        Arguments.of(
            "CallableStatement executeUpdate",
            INSERT_ONE,
            called(INSERT_ONE, s -> s.executeUpdate())),
        Arguments.of(
            "CallableStatement executeBatch",
            INSERT_ONE,
            called(
                INSERT_ONE,
                s -> {
                  s.addBatch();
                  s.executeBatch();
                })));
  }

  /** Something done with a statement. */
  @FunctionalInterface
  interface Use<S> {
    void on(S statement) throws SQLException;
  }

  private static Work plain(Use<Statement> use) {
    return connection -> {
      try (Statement statement = connection.createStatement()) {
        use.on(statement);
      }
    };
  }

  private static Work prepared(String sql, Use<PreparedStatement> use) {
    return connection -> {
      try (PreparedStatement statement = connection.prepareStatement(sql)) {
        statement.setInt(1, 1);
        use.on(statement);
      }
    };
  }

  private static Work called(String sql, Use<CallableStatement> use) {
    return connection -> {
      try (CallableStatement statement = connection.prepareCall(sql)) {
        statement.setInt(1, 1);
        use.on(statement);
      }
    };
  }

  @ParameterizedTest(name = "{0} is timed")
  @MethodSource("executions")
  void everyExecutionIsTimedOnce(String name, String sql, Work work) throws SQLException {
    SlowQueryDataSource dataSource = slowBy250().build();
    try (Connection connection = dataSource.getConnection()) {
      work.run(connection);
    }
    assertEquals(sql, only(dataSource).sql(), name);
    assertEquals(Duration.ofMillis(250), only(dataSource).duration(), name);
  }

  @Test
  @DisplayName("Statement executeLargeBatch is timed")
  void largeBatchIsTimed() throws SQLException {
    long[] counts = {1};
    SlowQueryDataSource dataSource =
        SlowQueryDataSource.wrap(stubDriver((proxy, method, args) -> counts))
            .clock(executionsTaking(250))
            .build();
    try (Connection connection = dataSource.getConnection();
        Statement statement = connection.createStatement()) {
      statement.addBatch(INSERT);
      assertSame(counts, statement.executeLargeBatch());
    }
    assertEquals(INSERT, only(dataSource).sql());
  }

  @Test
  @DisplayName("250 ms over a 200 ms threshold gives one SlowQuery, 199 ms and 200 ms give none")
  void thresholdDecides() throws SQLException {
    for (long millis : new long[] {199, 200, 250}) {
      SlowQueryDataSource dataSource =
          SlowQueryDataSource.wrap(original)
              .threshold(Duration.ofMillis(200))
              .clock(executionsTaking(millis))
              .build();
      run(dataSource, "select 7");
      assertEquals(millis > 200 ? 1 : 0, dataSource.slowQueries().size(), millis + " ms");
    }
  }

  // Caller

  @Test
  @DisplayName("caller is outside java., javax. and jdk. frames")
  void callerIsTheApplicationFrame() throws SQLException {
    SlowQueryDataSource dataSource = slowBy250().build();
    int line;
    try (Connection connection = dataSource.getConnection();
        Statement statement = connection.createStatement()) {
      line = new Throwable().getStackTrace()[0].getLineNumber() + 1;
      statement.execute("select 1");
    }
    assertEquals(
        SlowQueryDataSourceTest.class.getName()
            + ".callerIsTheApplicationFrame(SlowQueryDataSourceTest.java:"
            + line
            + ")",
        only(dataSource).caller());
  }

  // Plans

  @Test
  @DisplayName("EXPLAIN plan is produced for a lowercase select")
  void planOfASelect() throws SQLException {
    SlowQueryDataSource dataSource = slowBy250().planProvider(new DefaultPlanProvider()).build();
    run(dataSource, "select id from item");
    assertTrue(only(dataSource).plan().contains("SELECT"), only(dataSource).plan());
  }

  @Test
  void planOfASelectWithParameters() throws SQLException {
    SlowQueryDataSource dataSource = slowBy250().planProvider(new DefaultPlanProvider()).build();
    try (Connection connection = dataSource.getConnection();
        PreparedStatement statement =
            connection.prepareStatement("select id from item where id = ?")) {
      statement.setInt(1, 3);
      statement.execute();
    }
    assertTrue(only(dataSource).plan().contains("SELECT"), only(dataSource).plan());
  }

  @Test
  @DisplayName("PlanProvider runs on a separate connection")
  void planUsesItsOwnConnection() throws SQLException {
    SlowQueryDataSource dataSource =
        slowBy250().planProvider((connection, sql) -> sessionOf(connection)).build();
    String session;
    try (Connection connection = dataSource.getConnection()) {
      session = sessionOf(connection);
    }
    assertFalse(only(dataSource).plan().isEmpty());
    assertNotEquals(session, only(dataSource).plan());
  }

  private static String sessionOf(Connection connection) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet rows = statement.executeQuery("select session_id()")) {
      rows.next();
      return rows.getString(1);
    }
  }

  @Test
  @DisplayName("a plan failure never changes the query result")
  void planFailureIsContained() throws SQLException {
    PlanProvider checked =
        (connection, sql) -> {
          throw new SQLException("no plan");
        };
    PlanProvider unchecked =
        (connection, sql) -> {
          throw new IllegalStateException("no plan");
        };
    for (PlanProvider provider : List.of(checked, unchecked)) {
      SlowQueryDataSource dataSource = slowBy250().planProvider(provider).build();
      try (Connection connection = dataSource.getConnection();
          Statement statement = connection.createStatement();
          ResultSet rows = statement.executeQuery("select 42")) {
        assertTrue(rows.next());
        assertEquals(42, rows.getInt(1));
      }
      assertEquals("", only(dataSource).plan());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {INSERT, "select 1; delete from item", "delete from item"})
  void onlyASingleSelectIsExplained(String sql) throws SQLException {
    AtomicInteger calls = new AtomicInteger();
    SlowQueryDataSource dataSource =
        slowBy250()
            .planProvider(
                (connection, text) -> {
                  calls.incrementAndGet();
                  return "plan";
                })
            .build();
    run(dataSource, sql);
    assertEquals("", only(dataSource).plan());
    assertEquals(0, calls.get());
  }

  // Parameters

  private static void queryWithParameters(DataSource dataSource) throws SQLException {
    try (Connection connection = dataSource.getConnection();
        PreparedStatement statement =
            connection.prepareStatement(
                "select cast(? as int), cast(? as int), cast(? as varchar), cast(? as varchar)")) {
      statement.setInt(1, 7);
      statement.setNull(2, Types.INTEGER);
      statement.setString(3, "secret");
      statement.setString(4, null);
      statement.execute();
    }
  }

  @Test
  @DisplayName("parameter values are hidden by default")
  void parameterValuesAreHiddenByDefault() throws SQLException {
    SlowQueryDataSource dataSource = slowBy250().build();
    queryWithParameters(dataSource);
    assertEquals(4, only(dataSource).parameterCount());
    assertEquals(List.of(), only(dataSource).parameters());

    SlowQueryDataSource turnedOff = slowBy250().withParameters().withoutParameters().build();
    queryWithParameters(turnedOff);
    assertEquals(List.of(), only(turnedOff).parameters());
  }

  @Test
  void withParametersKeepsValuesAndNulls() throws SQLException {
    SlowQueryDataSource dataSource = slowBy250().withParameters().build();
    queryWithParameters(dataSource);
    assertEquals(4, only(dataSource).parameterCount());
    assertEquals(Arrays.asList(7, null, "secret", null), only(dataSource).parameters());
  }

  @Test
  void clearParametersForgetsEarlierValues() throws SQLException {
    SlowQueryDataSource dataSource = slowBy250().withParameters().build();
    try (Connection connection = dataSource.getConnection();
        PreparedStatement statement = connection.prepareStatement(INSERT_ONE)) {
      statement.setInt(1, 4);
      statement.clearParameters();
      statement.setInt(1, 5);
      statement.execute();
    }
    assertEquals(List.of(5), only(dataSource).parameters());
  }

  @Test
  void namedParametersAreCounted() throws SQLException {
    SlowQueryDataSource dataSource =
        SlowQueryDataSource.wrap(stubDriver((proxy, method, args) -> true))
            .clock(executionsTaking(250))
            .withParameters()
            .build();
    try (Connection connection = dataSource.getConnection();
        CallableStatement statement = connection.prepareCall("{call work(?)}")) {
      statement.setString("name", "value");
      assertTrue(statement.execute());
    }
    assertEquals(1, only(dataSource).parameterCount());
    assertEquals(List.of("value"), only(dataSource).parameters());
  }

  // Buffer, listener and SQL length

  @Test
  @DisplayName("the buffer keeps the latest entries")
  void bufferKeepsTheLatestEntries() throws SQLException {
    SlowQueryDataSource dataSource =
        SlowQueryDataSource.wrap(original)
            .maxEntries(2)
            .clock(executionsTaking(250, 250, 250))
            .build();
    for (int i = 1; i <= 3; i++) {
      run(dataSource, "select " + i);
    }
    assertEquals(
        List.of("select 2", "select 3"),
        dataSource.slowQueries().stream().map(SlowQuery::sql).toList());
  }

  @Test
  void bufferKeepsOneHundredEntriesByDefault() {
    SlowQueryDataSource dataSource = SlowQueryDataSource.wrap(original).build();
    for (int i = 0; i < 101; i++) {
      dataSource.capture("select " + i, Duration.ofSeconds(1), "caller", 0, List.of(), false);
    }
    assertEquals(100, dataSource.slowQueries().size());
    assertEquals("select 1", dataSource.slowQueries().get(0).sql());
  }

  @Test
  void listenerReceivesTheCapturedQuery() throws SQLException {
    List<SlowQuery> heard = new ArrayList<>();
    SlowQueryDataSource dataSource = slowBy250().listener(heard::add).build();
    run(dataSource, "select 1");
    assertEquals(dataSource.slowQueries(), heard);
  }

  @Test
  void aFailingListenerDoesNotReachTheApplication() throws SQLException {
    SlowQueryDataSource dataSource =
        slowBy250()
            .listener(
                query -> {
                  throw new IllegalStateException("listener");
                })
            .build();
    run(dataSource, "select 1");
    assertEquals("select 1", only(dataSource).sql());
  }

  @Test
  void longSqlIsTruncated() throws SQLException {
    SlowQueryDataSource dataSource = slowBy250().maxSqlLength(10).build();
    run(dataSource, "select 1234567");
    assertEquals("select ...", only(dataSource).sql());

    SlowQueryDataSource tiny = slowBy250().maxSqlLength(2).build();
    run(tiny, "select 1");
    assertEquals("se", only(tiny).sql());
  }

  // Transparency

  @Test
  @DisplayName("a driver SQLException reaches the caller unchanged and the statement is recorded")
  void sqlExceptionIsPropagatedUnchanged() throws SQLException {
    SQLException failure = new SQLException("driver", "42000", 17);
    SlowQueryDataSource dataSource =
        SlowQueryDataSource.wrap(
                stubDriver(
                    (proxy, method, args) -> {
                      throw failure;
                    }))
            .clock(executionsTaking(250))
            .build();
    try (Connection connection = dataSource.getConnection();
        Statement statement = connection.createStatement()) {
      assertSame(
          failure, assertThrows(SQLException.class, () -> statement.executeQuery("select 1")));
    }
    assertEquals("select 1", only(dataSource).sql());
  }

  @Test
  void statementsReturnTheWrappedConnection() throws SQLException {
    SlowQueryDataSource dataSource = SlowQueryDataSource.wrap(original).build();
    try (Connection connection = dataSource.getConnection();
        Statement statement = connection.createStatement();
        Statement other = connection.createStatement()) {
      Connection same = statement.getConnection();
      assertEquals(connection, same);
      assertEquals(connection.hashCode(), same.hashCode());
      assertNotEquals(statement, other);
      assertTrue(connection.toString().startsWith("SlowQueryProxy@"), connection.toString());
    }
  }

  @Test
  void unwrapReturnsTheOriginal() throws SQLException {
    SlowQueryDataSource dataSource = SlowQueryDataSource.wrap(original).build();
    assertSame(original, dataSource.unwrap(DataSource.class));
    assertSame(dataSource, dataSource.unwrap(SlowQueryDataSource.class));
    assertTrue(dataSource.isWrapperFor(JdbcDataSource.class));
    assertTrue(dataSource.isWrapperFor(SlowQueryDataSource.class));
    assertFalse(dataSource.isWrapperFor(String.class));
    assertThrows(SQLException.class, () -> dataSource.unwrap(String.class));
  }

  @Test
  void otherDataSourceMethodsAreDelegated() throws SQLException {
    SlowQueryDataSource dataSource = SlowQueryDataSource.wrap(original).build();
    PrintWriter writer = new PrintWriter(new StringWriter());
    dataSource.setLogWriter(writer);
    dataSource.setLoginTimeout(12);
    assertSame(writer, original.getLogWriter());
    assertSame(writer, dataSource.getLogWriter());
    assertEquals(12, original.getLoginTimeout());
    assertEquals(12, dataSource.getLoginTimeout());
    assertSame(original.getParentLogger(), dataSource.getParentLogger());
  }
}
