package dev.manish.dishpatch.timeclock.api;

import dev.manish.dishpatch.timeclock.application.LaborCost;
import dev.manish.dishpatch.timeclock.application.LaborCosts.AtLocation;
import dev.manish.dishpatch.timeclock.application.LaborCosts.OnDay;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What a location's hours cost beside what it sold: an estimate, and no payroll run.
 *
 * @param from the first day
 * @param to the last day
 * @param currency the location's currency
 * @param overtimeAfterHours after how many hours in a week the rest is overtime; absent for none
 * @param overtimePaidAs how many hours an hour of overtime is paid as
 * @param total all of it
 * @param days the days with hours or sales, earliest first
 * @param people everybody of the time sheet, by name
 * @param locations the asked location, and after it the others when they were asked for
 */
public record LaborCostResponse(
    LocalDate from,
    LocalDate to,
    String currency,
    Integer overtimeAfterHours,
    BigDecimal overtimePaidAs,
    LaborCostFigures total,
    List<LaborCostDay> days,
    List<LaborCostPerson> people,
    List<LaborCostLocation> locations) {

  private static final int SHARE_SCALE = 4;

  static LaborCostResponse of(List<AtLocation> costs) {
    AtLocation here = costs.getFirst();
    Currency currency = here.sheet().location().currency();
    return new LaborCostResponse(
        here.sheet().days().first(),
        here.sheet().days().last(),
        currency.getCurrencyCode(),
        here.sheet().rules().overtimeAfterHours(),
        LaborCost.OVERTIME_PAID_AS,
        LaborCostFigures.of(here.cost(), here.netSales(), currency),
        here.days().stream().map(day -> LaborCostDay.of(day, currency)).toList(),
        here.sheet().people().stream()
            .map(person ->
                new LaborCostPerson(
                    person.userId(),
                    person.name(),
                    LaborCostFigures.of(here.people().get(person.userId()), null, currency)))
            .toList(),
        costs.stream()
            .map(each ->
                new LaborCostLocation(
                    each.sheet().location().id(),
                    each.sheet().location().name(),
                    each.sheet().location().currency().getCurrencyCode(),
                    LaborCostFigures.of(
                        each.cost(), each.netSales(), each.sheet().location().currency())))
            .toList());
  }

  /**
   * What some hours cost.
   *
   * @param workedMinutes the hours
   * @param overtimeMinutes the part of them that is overtime
   * @param withoutRateMinutes the hours of people without a rate then, which are not in the cost
   * @param cost what the others cost
   * @param netSales food and drink after discounts, before tax, tips and fees; absent for a person
   * @param share the cost as a part of the sales, such as 0.2841; absent without sales
   */
  public record LaborCostFigures(
      long workedMinutes,
      long overtimeMinutes,
      long withoutRateMinutes,
      BigDecimal cost,
      BigDecimal netSales,
      @Schema(example = "0.2841") BigDecimal share) {

    static LaborCostFigures of(LaborCost cost, @Nullable BigDecimal netSales, Currency currency) {
      int digits = currency.getDefaultFractionDigits();
      return new LaborCostFigures(
          cost.worked().toMinutes(),
          cost.overtime().toMinutes(),
          cost.withoutRate().toMinutes(),
          cost.amount().setScale(digits, RoundingMode.UNNECESSARY),
          netSales == null ? null : netSales.setScale(digits, RoundingMode.UNNECESSARY),
          netSales == null || netSales.signum() <= 0
              ? null
              : cost.amount().divide(netSales, SHARE_SCALE, RoundingMode.HALF_UP));
    }
  }

  /**
   * One day. A shift costs on the day it began.
   *
   * @param date the day
   * @param figures what it cost and sold
   */
  public record LaborCostDay(LocalDate date, LaborCostFigures figures) {

    static LaborCostDay of(OnDay day, Currency currency) {
      return new LaborCostDay(day.day(), LaborCostFigures.of(day.cost(), day.netSales(), currency));
    }
  }

  /**
   * One person.
   *
   * @param userId the person
   * @param name their name
   * @param figures what their hours cost
   */
  public record LaborCostPerson(UUID userId, String name, LaborCostFigures figures) {}

  /**
   * One location, to compare it with others.
   *
   * @param locationId the location
   * @param name its name
   * @param currency its currency
   * @param figures what it cost and sold
   */
  public record LaborCostLocation(
      UUID locationId, String name, String currency, LaborCostFigures figures) {}
}
