# jdbc-slow-query-capture

A JDBC `DataSource` wrapper that captures slow queries with their duration, execution plan, and the application frame that sent them.

## Features

- Times `Statement`, `PreparedStatement`, and `CallableStatement` for `execute`, `executeQuery`, `executeUpdate`, `executeBatch`, `executeLargeUpdate`, and `executeLargeBatch`. A slow statement that fails is recorded too.
- Records queries whose measured duration is greater than the configured threshold (default 100 ms).
- Stores SQL (truncated to `maxSqlLength`, default 10,000 characters), duration, caller frame (`Class.method(File.java:line)`), parameter count, optional parameter values, and optional execution plan.
- Buffer keeps the latest `maxEntries` slow queries (default 100); when full, the oldest entry is evicted.
- Optional `SlowQueryListener` callback.
- `DefaultPlanProvider` prepares `EXPLAIN <sql>` on a separate connection from the wrapped `DataSource`, with every parameter bound to null; plans were tested on H2 only.

## Installation

This package is not published to a repository. Build and install it from a source checkout of this repository:

```bash
mvn install
```

Then add the dependency to your `pom.xml`:

```xml
<dependency>
    <groupId>io.github.trysac</groupId>
    <artifactId>jdbc-slow-query-capture</artifactId>
    <version>0.1.0</version>
</dependency>
```

## Usage

```java
import io.github.trysac.jdbc_slow_query_capture.*;
import javax.sql.DataSource;
import java.time.Duration;

SlowQueryDataSource wrap(DataSource original) {
  return SlowQueryDataSource.wrap(original)
      .threshold(Duration.ofMillis(200))
      .planProvider(new DefaultPlanProvider())
      .listener(query -> System.out.println(query.duration() + " " + query.sql()))
      .build();
}
```

`SlowQueryDataSource.slowQueries()` returns a snapshot list of captured `SlowQuery` entries (oldest first). A `SlowQueryListener` can be configured with `listener(...)`.

## Public API

- `SlowQueryDataSource.wrap(DataSource)` returns a builder. Builder options: `threshold(Duration)` (positive; default 100 ms), `maxEntries(int)` (positive; default 100), `withParameters()` / `withoutParameters()` (default off), `clock(Clock)` (default `Clock.systemUTC()`), `planProvider(PlanProvider)` (nullable), `listener(SlowQueryListener)` (nullable), `maxSqlLength(int)` (positive; default 10,000), and `build()`. Invalid builder values throw `IllegalArgumentException` with messages `threshold must be positive`, `maxEntries must be positive`, or `maxSqlLength must be positive`; null `DataSource`, threshold, or clock arguments throw `NullPointerException`.
- `slowQueries()` returns an immutable snapshot of the bounded buffer in insertion order; oldest entries are evicted when `maxEntries` is reached.
- `SlowQuery` exposes `sql()`, `duration()`, `caller()`, `parameterCount()`, `parameters()`, and `plan()`. SQL longer than `maxSqlLength` is truncated and ends with `...`. `parameters()` is empty unless `withParameters()` was enabled; `plan()` is empty when no provider is configured or plan retrieval fails.
- `PlanProvider.getPlan(Connection, String)` is called on a separate connection, only when the slow statement is a single `select` or `with` query. If it throws `SQLException` or `RuntimeException`, the captured query's `plan()` is empty and the original query result is unchanged. With a connection pool, leave room for that second connection: with a pool of one, the plan waits until the pool gives up.
- `DefaultPlanProvider` implements `PlanProvider` by preparing `EXPLAIN <sql>` and binding null to its parameters, so the plan can differ from the one used for the real values. It is intended for databases that support `EXPLAIN`; it was tested on H2.
- `SlowQueryListener.onSlowQuery(SlowQuery)` is called on the executing thread after a slow query is added to the buffer. A `RuntimeException` from the listener is logged at `FINE` and does not reach the application.
- JDBC `SQLException`s from the wrapped `DataSource` propagate unchanged. `unwrap(DataSource.class)` returns the original `DataSource`.

## How to verify

Run the test suite:

```bash
mvn test
```

Run every check of this repository (format, lint, tests, docs, secrets, audit):

```bash
java scripts/Check.java
```

The JaCoCo report is written to `target/site/jacoco/index.html`.

## License

MIT

Security notes: [docs/SECURITY.md](docs/SECURITY.md).
