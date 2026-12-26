# Project record

## Objective

DataSource wrapper that captures slow JDBC queries with their duration, execution plan and the application frame that sent them.

## Scope

- In scope: the public API (`SlowQueryDataSource`, `SlowQuery`, `PlanProvider`, `SlowQueryListener`, `DefaultPlanProvider`) and the behavior documented in [README.md](../README.md).
- Out of scope: query tuning advice, connection pooling, metrics exporters and drivers without `EXPLAIN`.

## Timeline

| Date | Event                                                 |
| ---- | ----------------------------------------------------- |
| 2026 | Repository created from the factory utility template. |

## Effort metrics

Measured values only; a value that has not been measured stays "pending measurement".

| Metric                  | Value               |
| ----------------------- | ------------------- |
| Tokens (input / output) | 2769049 / 133478    |
| Hours (human)           | pending measurement |
| Cost (USD)              | 0.2153              |
