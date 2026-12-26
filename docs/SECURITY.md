# Security notes

## Threat model

`io.github.trysac:jdbc-slow-query-capture` wraps a caller-supplied `DataSource` and adds in-memory buffering and optional callbacks. It does not perform authentication, authorization, encryption, or persistence.

Defended:

- **Plan retrieval errors are contained**: when a configured `PlanProvider` throws `SQLException` or `RuntimeException`, or the separate connection cannot be obtained, the plan is empty and the original query result is unchanged.
- **Buffer growth is bounded**: the buffer keeps at most `maxEntries` entries (default 100) and evicts the oldest entry; SQL is truncated to `maxSqlLength` (default 10,000 characters) with a trailing `...`.
- **Parameter values are off by default**: only `parameterCount()` is captured unless `withParameters()` is enabled.
- **Caller identification skips library and platform frames**: `CallerFinder` skips this library, its nested classes, and `java.`, `javax.`, `jdk.` frames.
- **Listener failures are contained**: a `RuntimeException` thrown by `SlowQueryListener.onSlowQuery` is logged at `FINE` and the query result is unchanged.

Not defended:

- **Sensitive data in captured queries**: SQL, caller frames, optional parameter values, and plans are stored in memory as given. There is no redaction, encryption, or access control. Enable `withParameters()` only when parameter values are safe to retain.
- **Untrusted SQL with `DefaultPlanProvider`**: `DefaultPlanProvider` prepares `EXPLAIN ` + SQL on a separate connection, only for a single `select` or `with` query. It does not sanitize SQL. On databases whose `EXPLAIN` executes the query, or for queries that call functions with side effects, use a custom `PlanProvider` or none.
- **Custom `PlanProvider` code**: a custom provider receives a connection from the wrapped `DataSource` and the SQL text; its behavior and data handling are the caller's responsibility.
- **Persistence and export**: captured entries are not written to disk or sent over the network by this library.

## Publishing

Releases are git tags; publishing to Maven Central needs a namespace account and a signing key, which are never stored in the repository.

To report a vulnerability, open an issue in the repository.
