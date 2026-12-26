package io.github.trysac.jdbc_slow_query_capture;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.ParameterMetaData;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Timing handler backing the JDBC proxies. */
final class TimingHandler implements InvocationHandler {

  private final Object target;
  private final SlowQueryDataSource dataSource;
  private final String sql;
  private final List<Object> parameterValues = new ArrayList<>();
  private int parameterCount = -1;
  private String lastBatchSql;

  private TimingHandler(Object target, SlowQueryDataSource dataSource, String sql) {
    this.target = target;
    this.dataSource = dataSource;
    this.sql = sql;
  }

  static Connection wrapConnection(Connection connection, SlowQueryDataSource dataSource) {
    return wrap(Connection.class, connection, dataSource, null);
  }

  private static <T> T wrap(
      Class<T> iface, Object target, SlowQueryDataSource dataSource, String sql) {
    return iface.cast(
        Proxy.newProxyInstance(
            iface.getClassLoader(),
            new Class<?>[] {iface},
            new TimingHandler(target, dataSource, sql)));
  }

  private static Statement wrapStatement(
      Statement statement, SlowQueryDataSource dataSource, String sql) {
    return wrap(Statement.class, statement, dataSource, sql);
  }

  private static PreparedStatement wrapPreparedStatement(
      PreparedStatement statement, SlowQueryDataSource dataSource, String sql) {
    return wrap(PreparedStatement.class, statement, dataSource, sql);
  }

  private static CallableStatement wrapCallableStatement(
      CallableStatement statement, SlowQueryDataSource dataSource, String sql) {
    return wrap(CallableStatement.class, statement, dataSource, sql);
  }

  @Override
  public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
    if (method.getDeclaringClass() == Object.class) {
      return invokeObject(proxy, method, args);
    }
    String name = method.getName();
    if (target instanceof Connection) {
      if (name.equals("createStatement")) {
        Statement statement = (Statement) invokeTarget(method, args);
        return wrapStatement(statement, dataSource, null);
      }
      if (name.equals("prepareStatement")) {
        String sqlText = firstStringArg(args);
        PreparedStatement prepared = (PreparedStatement) invokeTarget(method, args);
        return wrapPreparedStatement(prepared, dataSource, sqlText);
      }
      if (name.equals("prepareCall")) {
        String sqlText = firstStringArg(args);
        CallableStatement callable = (CallableStatement) invokeTarget(method, args);
        return wrapCallableStatement(callable, dataSource, sqlText);
      }
      return invokeTarget(method, args);
    }
    if (target instanceof PreparedStatement) {
      if (name.equals("clearParameters")) {
        parameterValues.clear();
        parameterCount = 0;
        return invokeTarget(method, args);
      }
      if (isPositionalSetter(method, name, args)) {
        record((Integer) args[0], args[1]);
        return invokeTarget(method, args);
      }
    }
    if (target instanceof Statement) {
      if (name.equals("addBatch")
          && sql == null
          && args != null
          && args.length == 1
          && args[0] instanceof String) {
        lastBatchSql = (String) args[0];
        return invokeTarget(method, args);
      }
      if (name.equals("clearBatch")) {
        lastBatchSql = null;
        return invokeTarget(method, args);
      }
      if (isTimedMethod(name)) {
        String sqlText = sql;
        if (sqlText == null) {
          if (args != null && args.length > 0 && args[0] instanceof String) {
            sqlText = (String) args[0];
          } else if (name.equals("executeBatch")) {
            sqlText = lastBatchSql;
          }
        }
        return timed(method, args, sqlText);
      }
    }
    return invokeTarget(method, args);
  }

  private static boolean isPositionalSetter(Method method, String name, Object[] args) {
    return name.startsWith("set")
        && args != null
        && args.length >= 2
        && args[0] instanceof Integer
        && method.getDeclaringClass() != Statement.class;
  }

  private static boolean isTimedMethod(String name) {
    return name.equals("execute")
        || name.equals("executeQuery")
        || name.equals("executeUpdate")
        || name.equals("executeBatch");
  }

  private static String firstStringArg(Object[] args) {
    if (args != null && args.length > 0 && args[0] instanceof String) {
      return (String) args[0];
    }
    return null;
  }

  private Object timed(Method method, Object[] args, String sqlText) throws Throwable {
    int paramCount = 0;
    List<Object> parameters = List.of();
    if (target instanceof PreparedStatement) {
      paramCount = resolveParameterCount();
      parameters = capturedParameters(paramCount);
    }
    Instant start = dataSource.clock().instant();
    Object result = invokeTarget(method, args);
    Instant end = dataSource.clock().instant();
    Duration duration = Duration.between(start, end);
    dataSource.captureSlowQuery(
        sqlText == null ? "" : sqlText,
        duration,
        CallerFinder.findCaller(),
        paramCount,
        parameters);
    return result;
  }

  private int resolveParameterCount() {
    if (parameterCount >= 0) {
      return parameterCount;
    }
    try {
      ParameterMetaData metadata = ((PreparedStatement) target).getParameterMetaData();
      parameterCount = metadata.getParameterCount();
    } catch (SQLException e) {
      parameterCount = parameterValues.size();
    }
    return parameterCount;
  }

  private List<Object> capturedParameters(int count) {
    if (!dataSource.withParameters()) {
      return List.of();
    }
    List<Object> result = new ArrayList<>(parameterValues);
    while (result.size() < count) {
      result.add(null);
    }
    return result;
  }

  private void record(int parameterIndex, Object value) {
    if (!dataSource.withParameters()) {
      return;
    }
    while (parameterValues.size() < parameterIndex) {
      parameterValues.add(null);
    }
    parameterValues.set(parameterIndex - 1, value);
  }

  private Object invokeTarget(Method method, Object[] args) throws Throwable {
    try {
      return method.invoke(target, args);
    } catch (InvocationTargetException e) {
      throw e.getCause();
    }
  }

  @SuppressWarnings("ReferenceEquality")
  private static Object invokeObject(Object proxy, Method method, Object[] args) {
    String name = method.getName();
    if (name.equals("equals")) {
      return proxy == args[0];
    }
    if (name.equals("hashCode")) {
      return System.identityHashCode(proxy);
    }
    if (name.equals("toString")) {
      return "SlowQueryProxy@" + Integer.toHexString(System.identityHashCode(proxy));
    }
    throw new UnsupportedOperationException(name);
  }
}
