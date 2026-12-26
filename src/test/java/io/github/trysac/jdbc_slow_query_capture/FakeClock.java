package io.github.trysac.jdbc_slow_query_capture;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;

/** A test clock that returns a predefined sequence of instants. */
final class FakeClock extends Clock {
  private final Deque<Instant> instants;

  FakeClock(Instant... instants) {
    this.instants = new ArrayDeque<>();
    for (Instant instant : instants) {
      this.instants.addLast(instant);
    }
  }

  @Override
  public ZoneId getZone() {
    return ZoneOffset.UTC;
  }

  @Override
  public Clock withZone(ZoneId zone) {
    return this;
  }

  @Override
  public Instant instant() {
    if (instants.size() == 1) {
      // Repeat last instant infinitely
      return instants.peekLast();
    }
    return instants.pollFirst();
  }
}
