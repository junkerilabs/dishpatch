package dev.manish.dishpatch.timeclock.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * What some shifts cost. An hour of overtime costs one and a half. Each shift is rounded to the
 * currency's smallest coin, so the days, the people and the file all add up to the same.
 *
 * @param worked the hours that count as work
 * @param overtime the part of them over the location's limit of a week
 * @param amount what the hours with a rate cost
 * @param withoutRate the hours of people who have no rate on that day, which cost nothing here
 */
public record LaborCost(
    Duration worked, Duration overtime, BigDecimal amount, Duration withoutRate) {

  /** How many hours an hour of overtime is paid as. */
  public static final BigDecimal OVERTIME_PAID_AS = new BigDecimal("1.5");

  /** No shifts. */
  public static final LaborCost NONE =
      new LaborCost(Duration.ZERO, Duration.ZERO, BigDecimal.ZERO, Duration.ZERO);

  private static final BigDecimal MINUTES = BigDecimal.valueOf(60);

  /** What one shift costs at a rate, or that it has none. */
  static LaborCost of(WorkedShift shift, Optional<BigDecimal> hourlyRate, int digits) {
    return hourlyRate
        .map(rate -> {
          BigDecimal regular =
              BigDecimal.valueOf(shift.worked().minus(shift.overtime()).toMinutes());
          BigDecimal paidAs =
              BigDecimal.valueOf(shift.overtime().toMinutes())
                  .multiply(OVERTIME_PAID_AS)
                  .add(regular);
          return new LaborCost(
              shift.worked(),
              shift.overtime(),
              rate.multiply(paidAs).divide(MINUTES, digits, RoundingMode.HALF_UP),
              Duration.ZERO);
        })
        .orElseGet(
            () -> new LaborCost(shift.worked(), shift.overtime(), BigDecimal.ZERO, shift.worked()));
  }

  /** What several came to. */
  static LaborCost sum(Stream<LaborCost> costs) {
    return costs.reduce(NONE, LaborCost::plus);
  }

  private LaborCost plus(LaborCost more) {
    return new LaborCost(
        worked.plus(more.worked),
        overtime.plus(more.overtime),
        amount.add(more.amount),
        withoutRate.plus(more.withoutRate));
  }
}
