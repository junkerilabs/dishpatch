package dev.manish.dishpatch.shared.mcp;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * The days a person asked about, as moments in time.
 *
 * @param start the start of the first day, or empty for no first day
 * @param end the end of the last day, or empty for no last day
 * @param text the days as the answer states them
 */
public record ToolPeriod(Optional<Instant> start, Optional<Instant> end, String text) {

  /**
   * Reads the days. A day starts at another moment in another time zone, so days asked about places
   * in more than one are refused instead of answered for the wrong hours.
   *
   * @param from the first day, or nothing for as far back as there are records
   * @param to the last day, or nothing for up to now and later
   * @param zones the time zones of the places asked about
   * @return the period
   * @throws DomainException with {@code VALIDATION_FAILED} when the last day is before the first,
   *     or the days mean different hours at the places
   */
  public static ToolPeriod of(
      @Nullable LocalDate from, @Nullable LocalDate to, Collection<ZoneId> zones) {
    if (from == null && to == null) {
      return new ToolPeriod(Optional.empty(), Optional.empty(), "everything on record");
    }
    if (from != null && to != null && to.isBefore(from)) {
      throw refused("The last day is before the first");
    }
    List<ZoneId> different = zones.stream().distinct().toList();
    if (different.size() > 1) {
      throw refused(
          "These locations are in different time zones, so a day has different hours at each. Name"
              + " one location to ask about certain days");
    }
    Optional<ZoneId> zone = different.stream().findFirst();
    return new ToolPeriod(
        zone.filter(at -> from != null).map(at -> from.atStartOfDay(at).toInstant()),
        zone.filter(at -> to != null).map(at -> to.plusDays(1).atStartOfDay(at).toInstant()),
        text(from, to));
  }

  private static String text(@Nullable LocalDate from, @Nullable LocalDate to) {
    if (from == null) {
      return "up to %s".formatted(to);
    }
    if (to == null) {
      return "since %s".formatted(from);
    }
    return from.equals(to) ? from.toString() : "%s to %s".formatted(from, to);
  }

  private static DomainException refused(String why) {
    return new DomainException(PlatformErrorCode.VALIDATION_FAILED, why);
  }
}
