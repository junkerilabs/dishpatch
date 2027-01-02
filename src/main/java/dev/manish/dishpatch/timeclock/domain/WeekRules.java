package dev.manish.dishpatch.timeclock.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * How a location counts a week of work, and which breaks its till offers.
 *
 * @param weekStartsOn the first day of the week
 * @param overtimeAfterHours after how many hours in a week the rest is overtime, or null for none
 * @param paidBreaks whether the till offers a paid break
 * @param unpaidBreaks whether the till offers an unpaid break
 * @param asksCashTips whether the till asks for the cash tips of a shift when somebody clocks out
 */
@Embeddable
public record WeekRules(
    @Enumerated(EnumType.STRING) @Column(nullable = false) DayOfWeek weekStartsOn,
    @Nullable Integer overtimeAfterHours,
    @Column(nullable = false) boolean paidBreaks,
    @Column(nullable = false) boolean unpaidBreaks,
    @Column(nullable = false) boolean asksCashTips) {

  /**
   * A week from Monday, overtime after 40 hours, and only clocking in and out, without breaks but
   * with the cash tips.
   */
  public static final WeekRules DEFAULT = new WeekRules(DayOfWeek.MONDAY, 40, false, false, true);

  /** Checks the first day is present. */
  public WeekRules {
    Objects.requireNonNull(weekStartsOn, "weekStartsOn");
  }

  /**
   * Whether the location has breaks at all.
   *
   * @return true when its till offers one
   */
  public boolean offersBreaks() {
    return paidBreaks || unpaidBreaks;
  }

  /**
   * The first day of the week that a day is in.
   *
   * @param day any day
   * @return that day or one before it
   */
  public LocalDate startOfWeek(LocalDate day) {
    return day.with(TemporalAdjusters.previousOrSame(weekStartsOn));
  }

  /**
   * The part of a week's work that is overtime.
   *
   * @param worked all of it
   * @return what is above the limit; zero without one
   */
  public Duration overtime(Duration worked) {
    if (overtimeAfterHours == null) {
      return Duration.ZERO;
    }
    Duration above = worked.minusHours(overtimeAfterHours);
    return above.isNegative() ? Duration.ZERO : above;
  }

  /**
   * The part of one shift that is overtime: what the week's work goes over the limit with it.
   *
   * @param before what the person worked in the week before the shift
   * @param shift what they worked in it
   * @return zero while the week stays within the limit
   */
  public Duration overtime(Duration before, Duration shift) {
    return overtime(before.plus(shift)).minus(overtime(before));
  }
}
