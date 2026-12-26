package io.github.trysac.jdbc_slow_query_capture;

/** Listener notified when a slow query is captured. */
@FunctionalInterface
public interface SlowQueryListener {
  /**
   * Called with the captured slow query.
   *
   * @param slowQuery the captured slow query
   */
  void onSlowQuery(SlowQuery slowQuery);
}
