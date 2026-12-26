# Architecture

## Overview

`jdbc-slow-query-capture` wraps a JDBC `DataSource` to time statement executions and capture those exceeding a configured threshold. The wrapper is built with a builder pattern and delegates all `DataSource` methods to the original while returning wrapped connections, which in turn return wrapped statements. Wrapping is implemented with `java.lang.reflect.Proxy` and a single `InvocationHandler`.

## Components

- **`SlowQueryDataSource`**: Main `DataSource` wrapper. Holds configuration (threshold, max entries, clock, plan provider, listener, max SQL length) and a synchronized `ArrayDeque` buffer of `SlowQuery` objects. Provides `capture` for the proxy handler and `slowQueries()` for retrieval. Delegates `DataSource` methods and handles `unwrap` / `isWrapperFor`.
- **`TimingHandler`**: `InvocationHandler` backing the JDBC proxies. Wraps `Connection`, `Statement`, `PreparedStatement`, and `CallableStatement`, times `execute`, `executeQuery`, `executeUpdate`, `executeLargeUpdate`, `executeBatch`, and `executeLargeBatch` (also when they fail), rethrows the driver's exception, records parameters by position or name, and tracks `addBatch` / `clearBatch` SQL for statement batches.
- **`SqlText`**: Decides whether a statement is a single `select` or `with` query, the only kind that is explained.
- **`SlowQuery`**: Immutable snapshot containing SQL (truncated to `maxSqlLength`), duration, caller, parameter count, parameter values (empty unless parameter capture was enabled), and plan (empty if unavailable).
- **`PlanProvider`**: Functional interface for obtaining execution plans. `DefaultPlanProvider` prepares `EXPLAIN <sql>`, with null parameters, on a separate connection from the original `DataSource` and returns the result set as text.
- **`SlowQueryListener`**: Functional interface for callbacks when a slow query is captured.
- **`CallerFinder`**: Walks the current thread stack and returns the first frame outside this library and outside `java.`, `javax.`, and `jdk.` packages (which hold the proxy frames), formatted as `Class.method(File.java:line)` when file and line are available.

## Thread Safety

- The buffer is synchronized; `slowQueries()` returns an immutable snapshot, and `capture` may be called concurrently from multiple statement executions.
- All other configuration fields are set at construction and are immutable after `build()`.
- A configured `SlowQueryListener` is called after the synchronized buffer update and outside the buffer lock; listener code may run concurrently for different slow queries. Its runtime exceptions are logged at `FINE`.

## Design Decisions

- **Dynamic proxies**: JDBC interfaces are wrapped with `Proxy.newProxyInstance`, so the library does not implement every JDBC method and delegates unknown methods to the target object.
- **SQL truncation**: To limit memory usage, SQL strings are truncated to a configurable maximum length (default 10,000 chars) and end with `...` when truncated.
- **Plan retrieval failure**: If a `PlanProvider` throws `SQLException` or `RuntimeException`, or the separate connection cannot be obtained, the plan field is set to an empty string and the original query result is unaffected.
- **Parameter capture**: By default only the parameter count is stored; values must be explicitly enabled via `withParameters()`. The count is resolved with `getParameterMetaData()`, falling back to the number of recorded values when that call fails.
- **Clock injection**: The builder accepts a `Clock` to allow deterministic testing without sleeping.
- **Buffer eviction**: When the buffer is full, the oldest entry is removed before the new one is added. `slowQueries()` returns the remaining entries in insertion order.
