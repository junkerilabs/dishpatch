package dev.manish.dishpatch.timeclock.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The times of one shift. A correction keeps them from before and after as JSON, in the shape the
 * API shows them in.
 *
 * <p>Worked time goes by what people read: every time is cut to its minute first, so the hours are
 * those between the times shown, and a column of them adds up.
 *
 * @param clockedInAt when the person began, or null when nobody knows
 * @param clockedOutAt when they stopped, or null while they work or when nobody knows
 * @param breaks their breaks, earliest first
 * @param cashTips the cash tips they declared for it, or null when nobody said any (KAN-509)
 */
public record ShiftTimes(
    @Nullable Instant clockedInAt,
    @Nullable Instant clockedOutAt,
    @NotNull @Size(max = ShiftTimes.MAX_BREAKS) List<@NotNull @Valid BreakTimes> breaks,
    @Schema(
            type = "string",
            example = "24.50",
            description =
                "The cash tips that the person declared for the shift. Left out of a correction,"
                    + " they stay as they were")
        @Nullable @DecimalMin("0") @Digits(integer = 6, fraction = 2) BigDecimal cashTips) {

  /** The most breaks a shift has. */
  public static final int MAX_BREAKS = 20;

  /**
   * A shift of which nobody said any cash tips.
   *
   * @param clockedInAt as above
   * @param clockedOutAt as above
   * @param breaks as above
   */
  public ShiftTimes(
      @Nullable Instant clockedInAt, @Nullable Instant clockedOutAt, List<BreakTimes> breaks) {
    this(clockedInAt, clockedOutAt, breaks, null);
  }

  /** Keeps the breaks in order; none when they are left out. */
  public ShiftTimes {
    cashTips = cashTips == null || cashTips.scale() >= 2 ? cashTips : cashTips.setScale(2);
    breaks =
        breaks == null
            ? List.of()
            : breaks.stream()
                .sorted(
                    Comparator.comparing(
                        BreakTimes::startedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
  }

  /**
   * These times with the cash tips of the ones they correct, unless they have their own. A shift
   * that goes on has none yet.
   *
   * @param before what was there
   * @return the times to keep
   */
  public ShiftTimes withTipsOf(ShiftTimes before) {
    BigDecimal kept = cashTips == null ? before.cashTips : cashTips;
    return new ShiftTimes(clockedInAt, clockedOutAt, breaks, clockedOutAt == null ? null : kept);
  }

  /**
   * The time that counts as work: from beginning to end without the unpaid breaks.
   *
   * @param now the end of a shift that is still going on
   * @return the time in whole minutes; zero without a beginning
   */
  public Duration worked(Instant now) {
    if (clockedInAt == null) {
      return Duration.ZERO;
    }
    Duration all = between(clockedInAt, clockedOutAt == null ? now : clockedOutAt);
    Duration worked = all.minus(onBreak(false, now));
    return worked.isNegative() ? Duration.ZERO : worked;
  }

  /**
   * The time on breaks of one sort.
   *
   * @param paid whether to add up the paid ones or the others
   * @param now the end of a break that is still going on
   * @return the time in whole minutes
   */
  public Duration onBreak(boolean paid, Instant now) {
    Instant last = clockedOutAt == null ? now : clockedOutAt;
    return breaks.stream()
        .filter(each -> each.paid() == paid)
        .map(each -> between(each.startedAt(), each.endedAt() == null ? last : each.endedAt()))
        .reduce(Duration.ZERO, Duration::plus);
  }

  /**
   * Whether the times make sense together: each ends after it begins, and the breaks are inside the
   * shift, over, and one after the other. A shift that goes on may have one break that goes on.
   *
   * @return true when they do
   */
  public boolean areInOrder() {
    if (clockedInAt == null || (clockedOutAt != null && !clockedOutAt.isAfter(clockedInAt))) {
      return false;
    }
    Instant free = clockedInAt;
    for (BreakTimes each : breaks) {
      if (free == null || each.startedAt().isBefore(free)) {
        return false;
      }
      if (each.endedAt() == null ? clockedOutAt != null : each.endsTooEarlyOrAfter(clockedOutAt)) {
        return false;
      }
      free = each.endedAt();
    }
    return true;
  }

  private static Duration between(Instant from, Instant to) {
    Duration time =
        Duration.between(from.truncatedTo(ChronoUnit.MINUTES), to.truncatedTo(ChronoUnit.MINUTES));
    return time.isNegative() ? Duration.ZERO : time;
  }

  /**
   * One break.
   *
   * @param paid whether it counts as work
   * @param startedAt when it began
   * @param endedAt when it ended, or null while it goes on
   */
  public record BreakTimes(
      @Schema(description = "Whether the break counts as work") @NotNull Boolean paid,
      @NotNull Instant startedAt,
      @Nullable Instant endedAt) {

    private boolean endsTooEarlyOrAfter(@Nullable Instant shiftEnd) {
      return !endedAt.isAfter(startedAt) || (shiftEnd != null && endedAt.isAfter(shiftEnd));
    }
  }
}
