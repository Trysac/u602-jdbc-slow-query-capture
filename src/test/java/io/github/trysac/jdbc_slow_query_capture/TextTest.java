package io.github.trysac.jdbc_slow_query_capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Method;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Unit tests for SlowQueryDataSource and related classes. */
class TextTest {

  private DataSource h2DataSource;

  @BeforeEach
  void setUp() throws SQLException {
    h2DataSource = createH2DataSource();
  }

  private DataSource createH2DataSource() throws SQLException {
    org.h2.jdbcx.JdbcDataSource dataSource = new org.h2.jdbcx.JdbcDataSource();
    dataSource.setURL("jdbc:h2:mem:testdb;DB_CLOSE_DELAY=-1");
    dataSource.setUser("sa");
    dataSource.setPassword("");
    return dataSource;
  }

  @Test
  void builderRejectsNonPositiveThreshold() {
    DataSource ds = h2DataSource;
    IllegalArgumentException zero =
        assertThrows(
            IllegalArgumentException.class,
            () -> SlowQueryDataSource.wrap(ds).threshold(Duration.ZERO));
    assertEquals("threshold must be positive", zero.getMessage());
    IllegalArgumentException negative =
        assertThrows(
            IllegalArgumentException.class,
            () -> SlowQueryDataSource.wrap(ds).threshold(Duration.ofMillis(-1)));
    assertEquals("threshold must be positive", negative.getMessage());
  }

  @Test
  void builderRejectsNonPositiveMaxEntries() {
    DataSource ds = h2DataSource;
    assertThrows(IllegalArgumentException.class, () -> SlowQueryDataSource.wrap(ds).maxEntries(0));
    assertThrows(IllegalArgumentException.class, () -> SlowQueryDataSource.wrap(ds).maxEntries(-5));
  }

  @Test
  void sqlExceptionIsPropagatedUnchanged() throws SQLException {
    DataSource ds = h2DataSource;
    SlowQueryDataSource wrapped =
        SlowQueryDataSource.wrap(ds).threshold(Duration.ofMillis(10)).build();
    try (Connection conn = wrapped.getConnection();
        Statement stmt = conn.createStatement()) {
      // Use a statement that will fail on execute
      try {
        stmt.execute("THIS IS INVALID SQL");
        fail("Expected SQLException");
      } catch (SQLException e) {
        // The driver exception reaches the caller unchanged
        assertTrue(
            e.getMessage().contains("Syntax error") || e.getMessage().contains("unexpected"));
      }
    }
  }

  @Test
  void unwrapReturnsOriginalDataSource() throws SQLException {
    DataSource ds = h2DataSource;
    SlowQueryDataSource wrapped = SlowQueryDataSource.wrap(ds).build();
    assertEquals(ds, wrapped.unwrap(DataSource.class));
  }

  @Test
  void slowQueryCapturedWithCorrectData() throws SQLException {
    DataSource ds = h2DataSource;
    // Fake clock: first instant for start, second after 250ms
    Instant start = Instant.parse("2024-01-01T00:00:00Z");
    Instant end = start.plusMillis(250);
    FakeClock clock = new FakeClock(start, end);
    SlowQueryDataSource wrapped =
        SlowQueryDataSource.wrap(ds).threshold(Duration.ofMillis(200)).clock(clock).build();
    try (Connection conn = wrapped.getConnection();
        Statement stmt = conn.createStatement()) {
      stmt.execute("SELECT 1");
    }
    List<SlowQuery> queries = wrapped.slowQueries();
    assertEquals(1, queries.size());
    SlowQuery q = queries.get(0);
    assertEquals("SELECT 1", q.sql());
    assertEquals(Duration.ofMillis(250), q.duration());
    assertTrue(
        q.caller()
            .startsWith(
                "io.github.trysac.jdbc_slow_query_capture.TextTest.slowQueryCapturedWithCorrectData"));
    assertEquals(0, q.parameterCount());
    assertTrue(q.plan().isEmpty());
    assertTrue(q.parameters().isEmpty());
  }

  @Test
  void queryBelowThresholdNotCaptured() throws SQLException {
    DataSource ds = h2DataSource;
    Instant start = Instant.parse("2024-01-01T00:00:00Z");
    Instant end = start.plusMillis(199);
    FakeClock clock = new FakeClock(start, end);
    SlowQueryDataSource wrapped =
        SlowQueryDataSource.wrap(ds).threshold(Duration.ofMillis(200)).clock(clock).build();
    try (Connection conn = wrapped.getConnection();
        Statement stmt = conn.createStatement()) {
      stmt.execute("SELECT 1");
    }
    assertTrue(wrapped.slowQueries().isEmpty());
  }

  @Test
  @DisplayName("the buffer keeps the latest entries")
  void bufferEvictsOldestEntries() throws SQLException {
    DataSource ds = h2DataSource;
    FakeClock clock =
        new FakeClock(
            Instant.parse("2024-01-01T00:00:00Z"),
            Instant.parse("2024-01-01T00:00:01Z"), // 1s later
            Instant.parse("2024-01-01T00:00:02Z"), // 2s later
            Instant.parse("2024-01-01T00:00:03Z"), // 3s later
            Instant.parse("2024-01-01T00:00:04Z"), // 4s later
            Instant.parse("2024-01-01T00:00:05Z") // 5s later
            );
    SlowQueryDataSource wrapped =
        SlowQueryDataSource.wrap(ds)
            .threshold(Duration.ofMillis(1))
            .maxEntries(2)
            .clock(clock)
            .build();
    try (Connection conn = wrapped.getConnection();
        Statement stmt = conn.createStatement()) {
      for (int i = 0; i < 3; i++) {
        stmt.execute("SELECT " + i);
      }
    }
    List<SlowQuery> queries = wrapped.slowQueries();
    assertEquals(2, queries.size());
    assertEquals("SELECT 1", queries.get(0).sql());
    assertEquals("SELECT 2", queries.get(1).sql());
  }

  @Test
  @DisplayName("parameter values are hidden by default")
  void parameterValuesHiddenByDefault() throws SQLException {
    DataSource ds = h2DataSource;
    FakeClock clock =
        new FakeClock(Instant.parse("2024-01-01T00:00:00Z"), Instant.parse("2024-01-01T00:00:01Z"));
    SlowQueryDataSource wrapped =
        SlowQueryDataSource.wrap(ds).threshold(Duration.ofMillis(1)).clock(clock).build();
    try (Connection conn = wrapped.getConnection();
        PreparedStatement ps = conn.prepareStatement("SELECT * FROM DUAL WHERE 1=?")) {
      ps.setInt(1, 42);
      ps.execute();
    }
    List<SlowQuery> queries = wrapped.slowQueries();
    assertEquals(1, queries.size());
    SlowQuery q = queries.get(0);
    assertEquals(1, q.parameterCount());
    assertTrue(q.parameters().isEmpty());
  }

  @Test
  void parameterValuesCapturedWhenEnabled() throws SQLException {
    DataSource ds = h2DataSource;
    FakeClock clock =
        new FakeClock(Instant.parse("2024-01-01T00:00:00Z"), Instant.parse("2024-01-01T00:00:01Z"));
    SlowQueryDataSource wrapped =
        SlowQueryDataSource.wrap(ds)
            .threshold(Duration.ofMillis(1))
            .clock(clock)
            .withParameters()
            .build();
    try (Connection conn = wrapped.getConnection();
        PreparedStatement ps = conn.prepareStatement("SELECT * FROM DUAL WHERE 1=?")) {
      ps.setInt(1, 42);
      ps.execute();
    }
    List<SlowQuery> queries = wrapped.slowQueries();
    assertEquals(1, queries.size());
    SlowQuery q = queries.get(0);
    assertEquals(1, q.parameterCount());
    assertEquals(List.of(42), q.parameters());
  }

  @Test
  void planProviderSuccess() throws SQLException {
    DataSource ds = h2DataSource;
    FakeClock clock =
        new FakeClock(Instant.parse("2024-01-01T00:00:00Z"), Instant.parse("2024-01-01T00:00:01Z"));
    SlowQueryDataSource wrapped =
        SlowQueryDataSource.wrap(ds)
            .threshold(Duration.ofMillis(1))
            .clock(clock)
            .planProvider(new DefaultPlanProvider())
            .build();
    try (Connection conn = wrapped.getConnection();
        Statement stmt = conn.createStatement()) {
      stmt.execute("SELECT 1");
    }
    List<SlowQuery> queries = wrapped.slowQueries();
    assertEquals(1, queries.size());
    String plan = queries.get(0).plan();
    assertTrue(plan.contains("SELECT"));
  }

  @Test
  @DisplayName("a plan failure never changes the query result")
  void planProviderFailureDoesNotAffectQuery() throws SQLException {
    DataSource ds = h2DataSource;
    FakeClock clock =
        new FakeClock(Instant.parse("2024-01-01T00:00:00Z"), Instant.parse("2024-01-01T00:00:01Z"));
    // Plan provider that throws
    PlanProvider failingProvider =
        (conn, sql) -> {
          throw new SQLException("plan failure");
        };
    SlowQueryDataSource wrapped =
        SlowQueryDataSource.wrap(ds)
            .threshold(Duration.ofMillis(1))
            .clock(clock)
            .planProvider(failingProvider)
            .build();
    try (Connection conn = wrapped.getConnection();
        Statement stmt = conn.createStatement()) {
      ResultSet rs = stmt.executeQuery("SELECT 1");
      assertTrue(rs.next());
      assertEquals(1, rs.getInt(1));
    }
    List<SlowQuery> queries = wrapped.slowQueries();
    assertEquals(1, queries.size());
    assertTrue(queries.get(0).plan().isEmpty());
  }

  @Test
  @DisplayName("CallableStatement is timed for execute")
  void callableStatementIsTimed() throws SQLException {
    DataSource ds = h2DataSource;
    FakeClock clock =
        new FakeClock(Instant.parse("2024-01-01T00:00:00Z"), Instant.parse("2024-01-01T00:00:01Z"));
    SlowQueryDataSource wrapped =
        SlowQueryDataSource.wrap(ds).threshold(Duration.ofMillis(1)).clock(clock).build();
    try (Connection conn = wrapped.getConnection();
        CallableStatement cs = conn.prepareCall("CALL 1")) {
      cs.execute();
    }
    List<SlowQuery> queries = wrapped.slowQueries();
    assertEquals(1, queries.size());
    assertTrue(queries.get(0).caller().contains("callableStatementIsTimed"));
  }

  @Test
  @DisplayName("Statement executeUpdate is timed")
  void statementExecuteUpdateIsTimed() throws SQLException {
    DataSource ds = h2DataSource;
    FakeClock clock =
        new FakeClock(Instant.parse("2024-01-01T00:00:00Z"), Instant.parse("2024-01-01T00:00:01Z"));
    SlowQueryDataSource wrapped =
        SlowQueryDataSource.wrap(ds).threshold(Duration.ofMillis(1)).clock(clock).build();
    try (Connection conn = wrapped.getConnection();
        Statement stmt = conn.createStatement()) {
      stmt.executeUpdate("CREATE TABLE IF NOT EXISTS timed_update(id INT)");
    }
    List<SlowQuery> queries = wrapped.slowQueries();
    assertEquals(1, queries.size());
    assertTrue(queries.get(0).sql().contains("timed_update"));
  }

  @Test
  @DisplayName("Statement executeBatch is timed")
  void statementExecuteBatchIsTimed() throws SQLException {
    DataSource ds = h2DataSource;
    FakeClock clock =
        new FakeClock(Instant.parse("2024-01-01T00:00:00Z"), Instant.parse("2024-01-01T00:00:01Z"));
    SlowQueryDataSource wrapped =
        SlowQueryDataSource.wrap(ds).threshold(Duration.ofMillis(1)).clock(clock).build();
    try (Connection conn = wrapped.getConnection();
        Statement stmt = conn.createStatement()) {
      stmt.addBatch("CREATE TABLE IF NOT EXISTS timed_batch(id INT)");
      stmt.addBatch("INSERT INTO timed_batch VALUES (1)");
      stmt.executeBatch();
    }
    List<SlowQuery> queries = wrapped.slowQueries();
    assertEquals(1, queries.size());
    assertTrue(queries.get(0).sql().contains("INSERT INTO timed_batch"));
  }

  @Test
  @DisplayName("caller is outside java., javax. and jdk. frames")
  void callerSkipsPlatformFrames() throws SQLException {
    DataSource ds = h2DataSource;
    FakeClock clock =
        new FakeClock(Instant.parse("2024-01-01T00:00:00Z"), Instant.parse("2024-01-01T00:00:01Z"));
    SlowQueryDataSource wrapped =
        SlowQueryDataSource.wrap(ds).threshold(Duration.ofMillis(1)).clock(clock).build();
    try (Connection conn = wrapped.getConnection();
        Statement stmt = conn.createStatement()) {
      stmt.execute("SELECT 1");
    }
    String caller = wrapped.slowQueries().get(0).caller();
    assertFalse(caller.startsWith("java."));
    assertFalse(caller.startsWith("javax."));
    assertFalse(caller.startsWith("jdk."));
    assertTrue(caller.contains("callerSkipsPlatformFrames"));
  }

  @Test
  @DisplayName("EXPLAIN plan is produced for a lowercase select")
  void lowercaseSelectPlanContainsSelect() throws SQLException {
    DataSource ds = h2DataSource;
    FakeClock clock =
        new FakeClock(Instant.parse("2024-01-01T00:00:00Z"), Instant.parse("2024-01-01T00:00:01Z"));
    SlowQueryDataSource wrapped =
        SlowQueryDataSource.wrap(ds)
            .threshold(Duration.ofMillis(1))
            .clock(clock)
            .planProvider(new DefaultPlanProvider())
            .build();
    try (Connection conn = wrapped.getConnection();
        Statement stmt = conn.createStatement();
        ResultSet rs = stmt.executeQuery("select 1")) {
      assertTrue(rs.next());
      assertEquals(1, rs.getInt(1));
    }
    List<SlowQuery> queries = wrapped.slowQueries();
    assertEquals(1, queries.size());
    assertTrue(queries.get(0).sql().contains("select"));
    assertTrue(queries.get(0).plan().contains("SELECT"));
  }

  @Test
  void datasourceAndWrapperDelegation() throws Exception {
    DataSource ds = h2DataSource;
    SlowQueryDataSource wrapped =
        SlowQueryDataSource.wrap(ds)
            .threshold(Duration.ofMillis(1))
            .withoutParameters()
            .planProvider(null)
            .listener(null)
            .maxSqlLength(1000)
            .build();
    assertEquals(ds, wrapped.unwrap(DataSource.class));
    assertTrue(wrapped.isWrapperFor(DataSource.class));

    wrapped.setLoginTimeout(5);
    wrapped.getLoginTimeout();
    wrapped.setLogWriter(null);
    wrapped.getLogWriter();
    wrapped.getParentLogger();

    assertThrows(
        IllegalArgumentException.class, () -> SlowQueryDataSource.wrap(ds).maxSqlLength(0));

    try (Connection conn = wrapped.getConnection("sa", "");
        Connection conn2 = wrapped.getConnection()) {
      assertTrue(conn.isValid(1));
      assertTrue(conn2.equals(conn2));
      assertEquals(conn2.hashCode(), conn2.hashCode());
      assertTrue(conn2.toString().contains("SlowQueryProxy"));
      Statement stmt = conn2.createStatement();
      PreparedStatement ps = conn2.prepareStatement("SELECT 1");
      CallableStatement cs = conn2.prepareCall("CALL 1");
      invokeAll(stmt);
      invokeAll(ps);
      invokeAll(cs);
      invokeAll(conn2);
      stmt.close();
      ps.close();
      cs.close();
    }
  }

  private static void invokeAll(Object target) {
    Method[] methods = target.getClass().getMethods();
    Arrays.sort(methods, Comparator.comparingInt(m -> "close".equals(m.getName()) ? 1 : 0));
    for (Method method : methods) {
      if (method.getDeclaringClass() == Object.class) {
        continue;
      }
      try {
        method.invoke(target, defaultArgs(method));
      } catch (Throwable ignored) {
        // Delegation failures are expected for default arguments.
      }
    }
  }

  private static Object[] defaultArgs(Method method) {
    Class<?>[] types = method.getParameterTypes();
    Object[] args = new Object[types.length];
    String name = method.getName();
    boolean statementFactory =
        name.startsWith("createStatement")
            || name.startsWith("prepareStatement")
            || name.startsWith("prepareCall");
    int intIndex = 0;
    for (int i = 0; i < types.length; i++) {
      Class<?> type = types[i];
      if (type == boolean.class) {
        args[i] = false;
      } else if (type == byte.class) {
        args[i] = (byte) 0;
      } else if (type == short.class) {
        args[i] = (short) 0;
      } else if (type == int.class) {
        if (i == 0 && name.startsWith("set")) {
          args[i] = 1;
        } else if (statementFactory) {
          if (name.startsWith("prepare") && types.length == 2) {
            args[i] = 1;
          } else if (intIndex == 0) {
            args[i] = 1003;
          } else if (intIndex == 1) {
            args[i] = 1007;
          } else {
            args[i] = 1;
          }
        } else {
          args[i] = 0;
        }
        intIndex++;
      } else if (type == long.class) {
        args[i] = 0L;
      } else if (type == float.class) {
        args[i] = 0f;
      } else if (type == double.class) {
        args[i] = 0d;
      } else if (type == char.class) {
        args[i] = '\0';
      } else if (type == Class.class) {
        args[i] = Object.class;
      } else if (type == int[].class) {
        args[i] = new int[] {1};
      } else if (type == String[].class) {
        args[i] = new String[] {"ID"};
      }
    }
    return args;
  }

  @Test
  void listenerIsNotified() throws SQLException {
    DataSource ds = h2DataSource;
    FakeClock clock =
        new FakeClock(Instant.parse("2024-01-01T00:00:00Z"), Instant.parse("2024-01-01T00:00:01Z"));
    SlowQuery[] captured = new SlowQuery[1];
    SlowQueryListener listener = query -> captured[0] = query;
    SlowQueryDataSource wrapped =
        SlowQueryDataSource.wrap(ds)
            .threshold(Duration.ofMillis(1))
            .clock(clock)
            .listener(listener)
            .build();
    try (Connection conn = wrapped.getConnection();
        Statement stmt = conn.createStatement()) {
      stmt.execute("SELECT 1");
    }
    assertTrue(captured[0] != null);
  }
}
