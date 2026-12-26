package io.github.trysac.jdbc_slow_query_capture;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.h2.jdbcx.JdbcDataSource;

class SlowQueryBufferPropertiesTest {

  @Property
  void bufferEqualsTheTailOfAPlainList(
      @ForAll @IntRange(min = 1, max = 12) int maxEntries,
      @ForAll @IntRange(min = 0, max = 40) int captured) {
    SlowQueryDataSource dataSource =
        SlowQueryDataSource.wrap(new JdbcDataSource()).maxEntries(maxEntries).build();
    List<String> model = new ArrayList<>();
    for (int i = 0; i < captured; i++) {
      String sql = "select " + i;
      model.add(sql);
      dataSource.capture(sql, Duration.ofSeconds(1), "caller", 0, List.of(), false);
    }
    assertEquals(
        model.subList(Math.max(0, captured - maxEntries), captured),
        dataSource.slowQueries().stream().map(SlowQuery::sql).toList());
  }

  @Property
  void onlyDurationsAboveTheThresholdAreSlow(
      @ForAll @IntRange(min = 1, max = 500) int thresholdMillis,
      @ForAll @IntRange(min = 0, max = 1000) int millis) {
    SlowQueryDataSource dataSource =
        SlowQueryDataSource.wrap(new JdbcDataSource())
            .threshold(Duration.ofMillis(thresholdMillis))
            .build();
    assertEquals(millis > thresholdMillis, dataSource.isSlow(Duration.ofMillis(millis)));
  }
}
