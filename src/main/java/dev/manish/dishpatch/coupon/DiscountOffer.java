package dev.manish.dishpatch.coupon;

import dev.manish.dishpatch.shared.error.DomainException;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What a discount without a code gives and when. An order keeps the offer it got, so a later change
 * of the discount is for later orders only. Amounts are in the currency of the order.
 *
 * @param type how it takes money off
 * @param percentOff for {@link Type#PERCENT_OFF}, and for {@link Type#BUY_X_GET_Y} unless it gives
 *     an amount: the share off, more than 0 and at most 100
 * @param amountOff for {@link Type#AMOUNT_OFF}, and for {@link Type#BUY_X_GET_Y} unless it gives a
 *     percent: the amount off the order, or off each dish when it is for some dishes only
 * @param freeItemId for {@link Type#FREE_ITEM}: the dish of which one is free
 * @param minimumSpend the food and drink the order needs, after what staff took off and without the
 *     free dish; {@code null} for none
 * @param maximumDiscount for {@link Type#PERCENT_OFF}: the most one order gets; {@code null} for no
 *     cap
 * @param buyQuantity for {@link Type#BUY_X_GET_Y}: how many dishes are bought at their full price
 * @param getQuantity for {@link Type#BUY_X_GET_Y}: how many are cheaper then
 * @param maxPerOrder for {@link Type#BUY_X_GET_Y}: how often one order gets it; {@code null} for as
 *     often as it fits
 * @param dishes the dishes that are cheaper, or that are bought for {@link Type#BUY_X_GET_Y}; all
 *     of them when it names none
 * @param cheaperDishes for {@link Type#BUY_X_GET_Y}: the dishes that are cheaper; the same as those
 *     bought when it names none
 * @param schedule the days, hours and dates it runs on
 * @param since since when the discount is like this
 */
public record DiscountOffer(
    Type type,
    @Nullable BigDecimal percentOff,
    @Nullable BigDecimal amountOff,
    @Nullable UUID freeItemId,
    @Nullable BigDecimal minimumSpend,
    @Nullable BigDecimal maximumDiscount,
    @Nullable Integer buyQuantity,
    @Nullable Integer getQuantity,
    @Nullable Integer maxPerOrder,
    Dishes dishes,
    Dishes cheaperDishes,
    Schedule schedule,
    Instant since) {

  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
  private static final int MOST_DISHES = 50;

  /**
   * Checks that the terms fit the type and that the amounts make sense.
   *
   * @throws DomainException with {@link CouponErrorCode#DISCOUNT_TERMS_INVALID} if they do not
   */
  public DiscountOffer {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(dishes, "dishes");
    Objects.requireNonNull(cheaperDishes, "cheaperDishes");
    Objects.requireNonNull(schedule, "schedule");
    Objects.requireNonNull(since, "since");
    boolean counts = buyQuantity != null && getQuantity != null;
    boolean noCounts =
        buyQuantity == null && getQuantity == null && maxPerOrder == null && cheaperDishes.all();
    boolean fits =
        switch (type) {
          case PERCENT_OFF ->
              percentOff != null && amountOff == null && freeItemId == null && noCounts;
          case AMOUNT_OFF ->
              amountOff != null
                  && percentOff == null
                  && freeItemId == null
                  && maximumDiscount == null
                  && noCounts;
          case FREE_ITEM ->
              freeItemId != null
                  && percentOff == null
                  && amountOff == null
                  && maximumDiscount == null
                  && dishes.all()
                  && noCounts;
          case BUY_X_GET_Y ->
              counts
                  && (percentOff == null) != (amountOff == null)
                  && freeItemId == null
                  && minimumSpend == null
                  && maximumDiscount == null;
        };
    if (!fits) {
      throw invalid("The terms do not fit a %s discount".formatted(type));
    }
    if (percentOff != null && (percentOff.signum() <= 0 || percentOff.compareTo(HUNDRED) > 0)) {
      throw invalid("The percentage off must be more than 0 and at most 100");
    }
    for (BigDecimal amount : new BigDecimal[] {amountOff, minimumSpend, maximumDiscount}) {
      if (amount != null && amount.signum() <= 0) {
        throw invalid("An amount must be more than zero, or left out");
      }
    }
    for (Integer count : new Integer[] {buyQuantity, getQuantity, maxPerOrder}) {
      if (count != null && (count < 1 || count > MOST_DISHES)) {
        throw invalid("A count must be 1 to %d".formatted(MOST_DISHES));
      }
    }
  }

  /**
   * Whether it is off everything on the order, and not off some dishes.
   *
   * @return true for a percent or an amount without dishes of its own
   */
  public boolean forWholeOrder() {
    return (type == Type.PERCENT_OFF || type == Type.AMOUNT_OFF) && dishes.all();
  }

  /**
   * Whether the discount was on when a dish was ordered.
   *
   * @param at when the dish was ordered
   * @param zone the location's time zone
   * @return true when it counts for the dish
   */
  public boolean runsAt(Instant at, ZoneId zone) {
    return !at.isBefore(since) && schedule.contains(at.atZone(zone));
  }

  private static DomainException invalid(String detail) {
    return new DomainException(CouponErrorCode.DISCOUNT_TERMS_INVALID, "%s.".formatted(detail));
  }

  /** How a discount without a code takes money off. */
  public enum Type {
    /** A share off the order or off some dishes, rounded down to the cent (BR-011). */
    PERCENT_OFF,
    /** An amount off the order, or off each of some dishes. */
    AMOUNT_OFF,
    /** One of a dish free at its own price; its extras are still paid. */
    FREE_ITEM,
    /** Some dishes cheaper or free for every few that are bought. */
    BUY_X_GET_Y
  }

  /**
   * Some dishes of the menu.
   *
   * @param items the dishes by themselves
   * @param categories the categories whose dishes are meant too
   */
  public record Dishes(Set<UUID> items, Set<UUID> categories) {

    /** Every dish. */
    public static final Dishes ALL = new Dishes(Set.of(), Set.of());

    /** Copies the sets. */
    public Dishes {
      items = Set.copyOf(items);
      categories = Set.copyOf(categories);
    }

    /**
     * Whether no dish is named, which means all of them.
     *
     * @return true when it is open
     */
    boolean all() {
      return items.isEmpty() && categories.isEmpty();
    }

    /**
     * Whether a dish is meant.
     *
     * @param item the dish, or {@code null} for something that is not on the menu
     * @param category its category
     * @return true when it is one of them
     */
    public boolean has(@Nullable UUID item, @Nullable UUID category) {
      return item != null
          && (all() || items.contains(item) || (category != null && categories.contains(category)));
    }
  }

  /**
   * When a discount runs, on the location's clock.
   *
   * @param days the days of the week; empty for every day
   * @param startsAt when it starts on each of them, or {@code null} for all day
   * @param endsAt when it ends, exclusive; before the start it is on the next day, which still
   *     counts as the day it started on
   * @param startsOn the first date, or {@code null}
   * @param endsOn the last date, or {@code null}
   */
  public record Schedule(
      Set<DayOfWeek> days,
      @Nullable LocalTime startsAt,
      @Nullable LocalTime endsAt,
      @Nullable LocalDate startsOn,
      @Nullable LocalDate endsOn) {

    /** At any time. */
    public static final Schedule ALWAYS = new Schedule(Set.of(), null, null, null, null);

    /**
     * Copies the days and checks the order of times and dates.
     *
     * @throws DomainException with {@link CouponErrorCode#DISCOUNT_TERMS_INVALID} if they make no
     *     sense
     */
    public Schedule {
      days = Set.copyOf(days);
      if ((startsAt == null) != (endsAt == null) || (startsAt != null && startsAt.equals(endsAt))) {
        throw invalid("Hours need a start and another end");
      }
      if (startsOn != null && endsOn != null && endsOn.isBefore(startsOn)) {
        throw invalid("The last day cannot be before the first");
      }
    }

    private boolean contains(ZonedDateTime at) {
      LocalTime time = at.toLocalTime();
      LocalDate day = at.toLocalDate();
      if (startsAt != null && endsAt != null) {
        boolean pastMidnight = endsAt.isBefore(startsAt);
        if (pastMidnight && time.isBefore(endsAt)) {
          day = day.minusDays(1);
        } else if (time.isBefore(startsAt) || (!pastMidnight && !time.isBefore(endsAt))) {
          return false;
        }
      }
      return (days.isEmpty() || days.contains(day.getDayOfWeek()))
          && (startsOn == null || !day.isBefore(startsOn))
          && (endsOn == null || !day.isAfter(endsOn));
    }
  }
}
