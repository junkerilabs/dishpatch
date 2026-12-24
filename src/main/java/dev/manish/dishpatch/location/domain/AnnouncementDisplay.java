package dev.manish.dishpatch.location.domain;

import java.time.DayOfWeek;
import java.util.Objects;
import java.util.Set;

/**
 * How, where, how often and on which days an announcement shows (KAN-313).
 *
 * @param type a pop-up or the bar
 * @param placement the pages it shows on
 * @param frequency how often one guest sees it
 * @param daysOfWeek the days it shows, in the location's time zone; empty for every day
 */
public record AnnouncementDisplay(
    AnnouncementType type,
    AnnouncementPlacement placement,
    AnnouncementFrequency frequency,
    Set<DayOfWeek> daysOfWeek) {

  /** Copies the days. */
  public AnnouncementDisplay {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(placement, "placement");
    Objects.requireNonNull(frequency, "frequency");
    daysOfWeek = Set.copyOf(daysOfWeek);
  }

  /**
   * A type's own rules, every day.
   *
   * @param type the type
   * @return the rules
   */
  public static AnnouncementDisplay defaultsFor(AnnouncementType type) {
    return new AnnouncementDisplay(
        type, type.defaultPlacement(), type.defaultFrequency(), Set.of());
  }
}
