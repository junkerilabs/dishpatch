package dev.manish.dishpatch.timeclock.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.timeclock.domain.ShiftTimes;
import dev.manish.dishpatch.timeclock.domain.TimeEntry;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class LaborCostTest {

  private static final Instant NINE = Instant.parse("2026-01-12T14:00:00Z");

  @Test
  void overtime_costsHalfMore() {
    LaborCost cost = LaborCost.of(shift(600, 120), Optional.of(new BigDecimal("10.00")), 2);

    // Eight hours at 10 and two at 15.
    assertThat(cost.amount()).isEqualByComparingTo("110.00");
    assertThat(cost.withoutRate()).isZero();
  }

  @Test
  void hoursWithoutRate_costNothing_andAreSaid() {
    LaborCost both =
        LaborCost.sum(
            Stream.of(
                LaborCost.of(shift(60, 0), Optional.of(new BigDecimal("10.00")), 2),
                LaborCost.of(shift(90, 30), Optional.empty(), 2)));

    assertThat(both.worked()).isEqualTo(Duration.ofMinutes(150));
    assertThat(both.overtime()).isEqualTo(Duration.ofMinutes(30));
    assertThat(both.withoutRate()).isEqualTo(Duration.ofMinutes(90));
    assertThat(both.amount()).isEqualByComparingTo("10.00");
  }

  /** So that the days, the people and the rows of a file add up to the same. */
  @Test
  void eachShift_isRoundedByItself() {
    LaborCost twenty = LaborCost.of(shift(20, 0), Optional.of(new BigDecimal("10.00")), 2);

    assertThat(twenty.amount()).isEqualTo("3.33");
    assertThat(LaborCost.sum(Stream.of(twenty, twenty, twenty)).amount()).isEqualTo("9.99");
  }

  private static WorkedShift shift(long worked, long overtime) {
    TimeEntry entry =
        new TimeEntry(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "Ana",
            new ShiftTimes(NINE, NINE.plusSeconds(worked * 60), List.of()));
    return new WorkedShift(entry, true, Duration.ofMinutes(worked), Duration.ofMinutes(overtime));
  }
}
