package io.github.trysac.jdbc_slow_query_capture;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import javax.sql.DataSource;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;

/** Property-based tests for buffer invariants. */
class TextPropertiesTest {

  private DataSource createDataSource() throws SQLException {
    org.h2.jdbcx.JdbcDataSource dataSource = new org.h2.jdbcx.JdbcDataSource();
    dataSource.setURL("jdbc:h2:mem:proptestdb;DB_CLOSE_DELAY=-1");
    dataSource.setUser("sa");
    dataSource.setPassword("");
    return dataSource;
  }

  @Property
  void bufferSizeNeverExceedsMaxEntries(@ForAll @IntRange(min = 1, max = 10) int maxEntries)
      throws SQLException {
    DataSource ds = createDataSource();
    // Use a fake clock that always returns same instant? We need durations > threshold, so we
    // advance a counter. Simpler: use a clock that returns increasing instants.
    FakeClock clock =
        new FakeClock(
            Instant.parse("2024-01-01T00:00:00Z"),
            Instant.parse("2024-01-01T00:00:01Z"),
            Instant.parse("2024-01-01T00:00:02Z"),
            Instant.parse("2024-01-01T00:00:03Z"),
            Instant.parse("2024-01-01T00:00:04Z"),
            Instant.parse("2024-01-01T00:00:05Z"),
            Instant.parse("2024-01-01T00:00:06Z"),
            Instant.parse("2024-01-01T00:00:07Z"),
            Instant.parse("2024-01-01T00:00:08Z"),
            Instant.parse("2024-01-01T00:00:09Z"),
            Instant.parse("2024-01-01T00:00:10Z"),
            Instant.parse("2024-01-01T00:00:11Z"));
    SlowQueryDataSource wrapped =
        SlowQueryDataSource.wrap(ds)
            .threshold(Duration.ofMillis(1))
            .maxEntries(maxEntries)
            .clock(clock)
            .build();
    try (java.sql.Connection conn = wrapped.getConnection();
        java.sql.Statement stmt = conn.createStatement()) {
      for (int i = 0; i < maxEntries + 3; i++) {
        stmt.execute("SELECT " + i);
      }
    }
    int size = wrapped.slowQueries().size();
    assertTrue(size <= maxEntries);
  }
}
