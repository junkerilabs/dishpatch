package dev.manish.dishpatch.location.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The later times a guest can order for at a location, as seen at one moment (KAN-298): every
 * quarter hour its {@link BusinessHours} can have an order ready at, up to the location's number of
 * days ahead. The storefront lists these times and checkout accepts only them, so the two never
 * disagree.
 */
public final class ScheduledTimes {

  /** The gap between the times offered, on the location's clock. */
  public static final Duration STEP = Duration.ofMinutes(15);

  private final ZoneId zone;
  private final boolean enabled;
  private final Instant soonest;
  private final LocalDate lastDate;
  private final List<Instant> times;

  /**
   * Works out the times.
   *
   * @param hours the location's hours, which offer nothing while ordering is paused
   * @param zone the location's time zone
   * @param settings whether orders can be scheduled, and how many days ahead
   * @param preparation how long an order takes to prepare
   * @param now the moment the guest is choosing at
   */
  public ScheduledTimes(
      BusinessHours hours,
      ZoneId zone,
      LocationSettings.ScheduledOrders settings,
      Duration preparation,
      Instant now) {
    this.zone = Objects.requireNonNull(zone, "zone");
    this.enabled = settings.enabled();
    this.soonest = now.plus(preparation);
    this.lastDate = now.atZone(zone).toLocalDate().plusDays(settings.daysAhead());
    this.times =
        enabled
            ? hours.readyTimes(now, preparation, STEP, Integer.MAX_VALUE).stream()
                .takeWhile(time -> !dateOf(time).isAfter(lastDate))
                .toList()
            : List.of();
  }

  /**
   * The times on one date.
   *
   * @param date the date in the location's time zone
   * @return the times in order; empty when there are none that day
   */
  public List<Instant> on(LocalDate date) {
    return times.stream().filter(time -> dateOf(time).equals(date)).toList();
  }

  /**
   * The first time offered.
   *
   * @return the time, or empty when there is none
   */
  public Optional<Instant> first() {
    return times.stream().findFirst();
  }

  /**
   * The last date an order can be scheduled for.
   *
   * @return the date in the location's time zone
   */
  public LocalDate lastDate() {
    return lastDate;
  }

  /**
   * The date a moment falls on at the location.
   *
   * @param time the moment
   * @return the date in the location's time zone
   */
  public LocalDate dateOf(Instant time) {
    return time.atZone(zone).toLocalDate();
  }

  /**
   * Why an order cannot be scheduled for a time.
   *
   * @param requested the time the guest asks for
   * @return the reason, or empty when the time is offered
   */
  public Optional<Refusal> refusal(Instant requested) {
    if (!enabled) {
      return Optional.of(Refusal.SCHEDULING_OFF);
    }
    if (requested.isBefore(soonest)) {
      return Optional.of(Refusal.TOO_SOON);
    }
    if (dateOf(requested).isAfter(lastDate)) {
      return Optional.of(Refusal.TOO_FAR_AHEAD);
    }
    return times.contains(requested) ? Optional.empty() : Optional.of(Refusal.NOT_AVAILABLE);
  }

  /** Why a time is refused. */
  public enum Refusal {
    /** The location takes no scheduled orders. */
    SCHEDULING_OFF,
    /** The time has passed, or leaves less than the preparation time. */
    TOO_SOON,
    /** The date is past the location's last one. */
    TOO_FAR_AHEAD,
    /** The location cannot have an order ready then, such as while it is closed. */
    NOT_AVAILABLE
  }
}
