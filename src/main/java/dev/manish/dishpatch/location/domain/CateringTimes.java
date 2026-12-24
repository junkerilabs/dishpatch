package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.location.domain.ScheduledTimes.Refusal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The times a guest can order catering for at a location, as seen at one moment (KAN-304): every
 * quarter hour of its catering hours, from its notice to its days ahead. A date the location closes
 * has none, and a date with special hours only the times the doors are open.
 */
public final class CateringTimes {

  /** More quarter hours than any date holds, the one the clocks go back on included. */
  private static final int MOST_TIMES_A_DAY = 100;

  private final ZoneId zone;
  private final CateringRules rules;
  private final Map<LocalDate, Optional<OpeningWindow>> special;
  private final Instant soonest;
  private final LocalDate firstDate;
  private final LocalDate lastDate;
  private final BusinessHours cateringHours;
  private final BusinessHours specialHours;

  /**
   * Works out the times.
   *
   * @param zone the location's time zone
   * @param rules what the location accepts
   * @param hours the weekly windows it hands catering orders over in
   * @param special the dates with special hours: a window, or empty for closed
   * @param closedUntil when an early closure ends, or {@link BusinessHours#NOT_CLOSED}
   * @param now the moment the guest is choosing at
   */
  public CateringTimes(
      ZoneId zone,
      CateringRules rules,
      List<OpeningWindow> hours,
      Map<LocalDate, Optional<OpeningWindow>> special,
      Instant closedUntil,
      Instant now) {
    this.zone = Objects.requireNonNull(zone, "zone");
    this.rules = Objects.requireNonNull(rules, "rules");
    this.special = Map.copyOf(special);
    this.soonest = now.plus(Duration.ofMinutes(rules.preparationMinutes()));
    LocalDate today = dateOf(now);
    this.firstDate = today.plusDays(rules.minNoticeDays());
    this.lastDate = today.plusDays(rules.daysAhead());
    Map<LocalDate, Optional<OpeningWindow>> closed = new HashMap<>(special);
    closed.values().removeIf(Optional::isPresent);
    this.cateringHours = new BusinessHours(zone, hours, closed, Duration.ZERO, closedUntil, true);
    this.specialHours =
        new BusinessHours(zone, List.of(), special, Duration.ZERO, closedUntil, true);
  }

  /**
   * The times on one date.
   *
   * @param date the date in the location's time zone
   * @return the times in order; empty when there are none that day
   */
  public List<Instant> on(LocalDate date) {
    if (!rules.enabled() || date.isBefore(firstDate) || date.isAfter(lastDate)) {
      return List.of();
    }
    Instant dayStarts = date.atStartOfDay(zone).toInstant();
    Instant from = dayStarts.isBefore(soonest) ? soonest : dayStarts;
    // The hours are when orders are handed over, so the kitchen may start before they open.
    return cateringHours
        .readyTimes(from, Duration.ZERO, ScheduledTimes.STEP, MOST_TIMES_A_DAY)
        .stream()
        .takeWhile(time -> dateOf(time).equals(date))
        .filter(time -> !special.containsKey(date) || specialHours.isOpenAt(time))
        .toList();
  }

  /**
   * The first time offered.
   *
   * @return the time, or empty when there is none within the lookahead of the hours
   */
  public Optional<Instant> first() {
    return Stream.iterate(firstDate, date -> date.plusDays(1))
        .limit(BusinessHours.LOOKAHEAD_DAYS)
        .flatMap(date -> on(date).stream())
        .findFirst();
  }

  /**
   * The last date catering can be ordered for.
   *
   * @return the date in the location's time zone
   */
  public LocalDate lastDate() {
    return lastDate;
  }

  /**
   * The date a moment falls on at the location, which its daily limit counts by.
   *
   * @param time the moment
   * @return the date in the location's time zone
   */
  public LocalDate dateOf(Instant time) {
    return time.atZone(zone).toLocalDate();
  }

  /**
   * Why catering cannot be ordered for a time.
   *
   * @param requested the time the guest asks for
   * @return the reason, or empty when the time is offered
   */
  public Optional<Refusal> refusal(Instant requested) {
    if (!rules.enabled()) {
      return Optional.of(Refusal.SCHEDULING_OFF);
    }
    LocalDate date = dateOf(requested);
    if (requested.isBefore(soonest) || date.isBefore(firstDate)) {
      return Optional.of(Refusal.TOO_SOON);
    }
    if (date.isAfter(lastDate)) {
      return Optional.of(Refusal.TOO_FAR_AHEAD);
    }
    return on(date).contains(requested) ? Optional.empty() : Optional.of(Refusal.NOT_AVAILABLE);
  }
}
