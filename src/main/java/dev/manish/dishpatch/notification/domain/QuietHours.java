package dev.manish.dishpatch.notification.domain;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Objects;

/**
 * When a person's phones stay quiet, on their own clock (KAN-371). A message that would come then
 * is not sent at all: in the morning it would be old news, and the order board, the bookings and
 * the emails still have it.
 *
 * @param startsAt the first quiet minute
 * @param endsAt when messages come again; before the start, it is the next day's
 * @param timeZone the clock both are on
 */
public record QuietHours(LocalTime startsAt, LocalTime endsAt, ZoneId timeZone) {

  /**
   * Requires every part.
   *
   * @throws IllegalArgumentException when both are the same time
   */
  public QuietHours {
    Objects.requireNonNull(startsAt, "startsAt");
    Objects.requireNonNull(endsAt, "endsAt");
    Objects.requireNonNull(timeZone, "timeZone");
    if (startsAt.equals(endsAt)) {
      throw new IllegalArgumentException("Quiet hours must start and end at different times");
    }
  }

  /**
   * Whether a moment is inside them.
   *
   * @param moment the moment
   * @return true when nothing is sent
   */
  public boolean contain(Instant moment) {
    LocalTime time = moment.atZone(timeZone).toLocalTime();
    boolean started = !time.isBefore(startsAt);
    boolean going = time.isBefore(endsAt);
    return startsAt.isBefore(endsAt) ? started && going : started || going;
  }
}
