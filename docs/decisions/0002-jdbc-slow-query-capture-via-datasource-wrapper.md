# JDBC Slow Query Capture via DataSource Wrapper

Status: accepted (generated, pending human review)

## Context

Need to identify which application code issues slow database queries. Existing database logs show SQL but not the originating code. This library wraps a DataSource to time statements and capture contextual info.

## Decision

Implement a DataSource wrapper that delegates to the original, returns wrapped connections and statements, and times executions. Capture slow queries exceeding a threshold, including SQL, duration, caller frame, parameter count (optionally values), and execution plan via a pluggable PlanProvider. Use a bounded buffer with configurable max entries.

## Consequences

The wrapper adds a small overhead to every statement execution. It requires the application to use the wrapped DataSource instead of the original. Plan retrieval might add load on the database if many queries are slow. SQL truncation and buffer bounds mitigate memory concerns.
