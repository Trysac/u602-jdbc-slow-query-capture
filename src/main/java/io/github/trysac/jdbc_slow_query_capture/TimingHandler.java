package io.github.trysac.jdbc_slow_query_capture;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Wraps connections and statements in proxies that time every execution. */
final class TimingHandler {

  private static final Object[] NO_ARGUMENTS = {};

  private static final Set<String> EXECUTIONS =
      Set.of(
          "execute",
          "executeQuery",
          "executeUpdate",
          "executeLargeUpdate",
          "executeBatch",
          "executeLargeBatch");

  private TimingHandler() {}

  /** Returns a connection whose statements report slow executions to the source. */
  static Connection wrapConnection(Connection target, SlowQueryDataSource source) {
    return proxy(Connection.class, new ConnectionHandler(target, source));
  }

  private static <T> T proxy(Class<T> type, InvocationHandler handler) {
    return type.cast(
        Proxy.newProxyInstance(
            TimingHandler.class.getClassLoader(), new Class<?>[] {type}, handler));
  }

  /** Forwards calls to the driver object and rethrows its exceptions unchanged. */
  private abstract static class DelegatingHandler implements InvocationHandler {

    private final Object target;

    DelegatingHandler(Object target) {
      this.target = target;
    }

    abstract Object handle(Object proxy, Method method, Object[] arguments) throws Throwable;

    @Override
    public final Object invoke(Object proxy, Method method, Object[] arguments) throws Throwable {
      Object[] values = arguments == null ? NO_ARGUMENTS : arguments;
      if (method.getDeclaringClass() == Object.class) {
        return switch (method.getName()) {
          case "equals" -> proxy == values[0];
          case "hashCode" -> System.identityHashCode(proxy);
          default -> "SlowQueryProxy@" + Integer.toHexString(System.identityHashCode(proxy));
        };
      }
      return handle(proxy, method, values);
    }

    final Object callTarget(Method method, Object[] arguments) throws Throwable {
      try {
        return method.invoke(target, arguments);
      } catch (InvocationTargetException e) {
        throw e.getTargetException();
      }
    }
  }

  private static final class ConnectionHandler extends DelegatingHandler {

    private final SlowQueryDataSource source;

    ConnectionHandler(Connection target, SlowQueryDataSource source) {
      super(target);
      this.source = source;
    }

    @Override
    Object handle(Object proxy, Method method, Object[] arguments) throws Throwable {
      Object result = callTarget(method, arguments);
      return switch (method.getName()) {
        case "createStatement" -> statement(Statement.class, result, proxy, null);
        case "prepareStatement" ->
            statement(PreparedStatement.class, result, proxy, (String) arguments[0]);
        case "prepareCall" ->
            statement(CallableStatement.class, result, proxy, (String) arguments[0]);
        default -> result;
      };
    }

    private <T> T statement(Class<T> type, Object target, Object connection, String sql) {
      return proxy(type, new StatementHandler(target, source, connection, sql));
    }
  }

  private static final class StatementHandler extends DelegatingHandler {

    private final SlowQueryDataSource source;
    private final Object connection;
    private final String preparedSql;
    private final List<String> batch = new ArrayList<>();
    private final TreeMap<Integer, Object> positional = new TreeMap<>();
    private final Map<String, Object> named = new LinkedHashMap<>();

    StatementHandler(
        Object target, SlowQueryDataSource source, Object connection, String preparedSql) {
      super(target);
      this.source = source;
      this.connection = connection;
      this.preparedSql = preparedSql;
    }

    @Override
    Object handle(Object proxy, Method method, Object[] arguments) throws Throwable {
      if (EXECUTIONS.contains(method.getName())) {
        return execute(method, arguments);
      }
      Object result = callTarget(method, arguments);
      if (method.getName().equals("getConnection")) {
        return connection;
      }
      remember(method.getName(), arguments);
      return result;
    }

    private Object execute(Method method, Object[] arguments) throws Throwable {
      boolean isBatch = method.getName().endsWith("Batch");
      String sql = sqlOf(arguments);
      Instant start = source.clock().instant();
      try {
        return callTarget(method, arguments);
      } finally {
        Duration duration = Duration.between(start, source.clock().instant());
        if (isBatch) {
          batch.clear();
        }
        if (source.isSlow(duration)) {
          source.capture(
              sql,
              duration,
              CallerFinder.findCaller(),
              parameterCount(),
              parameterValues(),
              !isBatch);
        }
      }
    }

    private String sqlOf(Object[] arguments) {
      if (arguments.length > 0 && arguments[0] instanceof String text) {
        return text;
      }
      return preparedSql == null ? String.join("; ", batch) : preparedSql;
    }

    private void remember(String name, Object[] arguments) {
      if (name.startsWith("set") && arguments.length >= 2) {
        boolean keep = source.withParameters() && !name.equals("setNull");
        Object value = keep ? arguments[1] : null;
        if (arguments[0] instanceof Integer index) {
          positional.put(index, value);
        } else {
          named.put(String.valueOf(arguments[0]), value);
        }
      } else if (name.equals("clearParameters")) {
        positional.clear();
        named.clear();
      } else if (name.equals("addBatch") && arguments.length == 1) {
        batch.add((String) arguments[0]);
      } else if (name.equals("clearBatch")) {
        batch.clear();
      }
    }

    private int parameterCount() {
      return (positional.isEmpty() ? 0 : positional.lastKey()) + named.size();
    }

    private List<Object> parameterValues() {
      List<Object> values = new ArrayList<>();
      if (source.withParameters()) {
        int last = positional.isEmpty() ? 0 : positional.lastKey();
        for (int index = 1; index <= last; index++) {
          values.add(positional.get(index));
        }
        values.addAll(named.values());
      }
      return values;
    }
  }
}
