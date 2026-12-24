package dev.manish.dishpatch.notification.application;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** How every email to a customer writes a time: on the location's clock, with its zone. */
final class EmailTimes {

  private static final DateTimeFormatter FORMAT =
      DateTimeFormatter.ofPattern("EEEE, MMMM d 'at' h:mm a z", Locale.US);

  private EmailTimes() {}

  /**
   * A time in words.
   *
   * @param time the moment
   * @param zone the location's time zone
   * @return the time, such as "Saturday, December 19 at 12:00 PM EST"
   */
  static String format(Instant time, ZoneId zone) {
    return FORMAT.format(time.atZone(zone));
  }
}
