package dev.manish.dishpatch.reservation.api;

import dev.manish.dishpatch.location.NamedLocations;
import dev.manish.dishpatch.location.NamedLocations.NamedLocation;
import dev.manish.dishpatch.reservation.ReservationStatus;
import dev.manish.dishpatch.reservation.ReservationView;
import dev.manish.dishpatch.reservation.application.StaffReservations;
import dev.manish.dishpatch.reservation.application.StaffReservations.Entry;
import dev.manish.dishpatch.shared.mcp.ToolCaller;
import dev.manish.dishpatch.shared.mcp.ToolText;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.Clock;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

/** What a chat assistant may ask about table bookings (KAN-398). */
@Component
public class ReservationTools {

  private static final int MOST_LOCATIONS = 10;

  /** How many bookings of a day are counted; no single location seats more parties. */
  private static final int MOST_COUNTED = 500;

  private static final int LISTED = 100;
  private static final int EACH_OF_SEVERAL = 25;

  private final ToolCaller caller;
  private final NamedLocations locations;
  private final StaffReservations reservations;
  private final Clock clock;

  /**
   * Creates the tools.
   *
   * @param caller whom they answer
   * @param locations finds the locations by name
   * @param reservations reads the bookings
   * @param clock decides today
   */
  ReservationTools(
      ToolCaller caller, NamedLocations locations, StaffReservations reservations, Clock clock) {
    this.caller = caller;
    this.locations = locations;
    this.reservations = reservations;
    this.clock = clock;
  }

  /**
   * A day's bookings.
   *
   * @param location only this location
   * @param date the day
   * @return the bookings by location
   */
  @McpTool(
      name = "dishpatch_list_reservations",
      title = "Table bookings of a day",
      description =
          "Shows the table bookings of one day by location: how many there are of each"
              + " status, how many guests are expected, and each booking with its time, party size"
              + " and the guest's name. Today unless a date is given.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Table bookings of a day",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public BookingsAnswer listReservations(
      @McpToolParam(
              required = false,
              description = "The name of one location. Leave it out for all of the person's.")
          @Nullable String location,
      @McpToolParam(
              required = false,
              description = "The day, such as 2026-12-31. Leave it out for today.")
          @Nullable LocalDate date) {
    StaffMember person = caller.person();
    List<NamedLocation> chosen = locations.choose(person, location);
    int listed = chosen.size() == 1 ? LISTED : EACH_OF_SEVERAL;
    return new BookingsAnswer(
        chosen.stream()
            .limit(MOST_LOCATIONS)
            .map(place -> {
              LocalDate day =
                  Objects.requireNonNullElseGet(
                      date, () -> LocalDate.now(clock.withZone(place.timeZone())));
              return DayBookings.of(
                  place,
                  day,
                  reservations.on(
                      person,
                      place.id(),
                      day,
                      PageRequest.of(0, MOST_COUNTED, Sort.by("startsAt", "id"))),
                  listed);
            })
            .toList(),
        Math.max(0, chosen.size() - MOST_LOCATIONS));
  }

  /**
   * Bookings by location.
   *
   * @param locations each location's
   * @param locationsLeftOut how many more there are; name one to see its bookings
   */
  public record BookingsAnswer(List<DayBookings> locations, int locationsLeftOut) {}

  /**
   * One location's bookings on a day.
   *
   * @param location the location
   * @param date the day
   * @param timeZone the zone of its times
   * @param count how many bookings there are, cancelled ones included
   * @param countsByStatus how many have each status
   * @param guestsExpected the guests of the parties that are booked or seated; left out when there
   *     are too many bookings to add up
   * @param bookings the bookings by time
   * @param bookingsLeftOut how many more there are than are listed
   */
  public record DayBookings(
      String location,
      String date,
      String timeZone,
      long count,
      List<StatusCount> countsByStatus,
      @Nullable Integer guestsExpected,
      List<Booking> bookings,
      long bookingsLeftOut) {

    static DayBookings of(NamedLocation place, LocalDate day, Page<Entry> page, int listed) {
      Map<ReservationStatus, Integer> counts = new EnumMap<>(ReservationStatus.class);
      int guests = 0;
      for (Entry entry : page) {
        ReservationView booking = entry.reservation();
        counts.merge(booking.status(), 1, Integer::sum);
        if (booking.status() == ReservationStatus.BOOKED
            || booking.status() == ReservationStatus.SEATED) {
          guests += booking.partySize();
        }
      }
      List<Booking> bookings = page.stream().limit(listed).map(Booking::of).toList();
      return new DayBookings(
          place.name(),
          day.toString(),
          place.timeZone().getId(),
          page.getTotalElements(),
          page.hasNext()
              ? List.of()
              : counts.entrySet().stream()
                  .map(count -> new StatusCount(count.getKey(), count.getValue()))
                  .toList(),
          page.hasNext() ? null : guests,
          bookings,
          page.getTotalElements() - bookings.size());
    }
  }

  /**
   * How many bookings have a status.
   *
   * @param status the status
   * @param count how many
   */
  public record StatusCount(ReservationStatus status, int count) {}

  /**
   * One booking.
   *
   * @param at when the party comes, on the location's clock
   * @param partySize how many guests
   * @param status where it stands
   * @param guestName who booked
   * @param guestWrittenNote what they wrote with it; left out when nothing
   */
  public record Booking(
      String at,
      int partySize,
      ReservationStatus status,
      String guestName,
      @Nullable String guestWrittenNote) {

    static Booking of(Entry entry) {
      ReservationView booking = entry.reservation();
      String note = booking.guest().note();
      return new Booking(
          ToolText.time(booking.startsAt(), entry.zone()),
          booking.partySize(),
          booking.status(),
          booking.guest().name(),
          note == null || note.isBlank() ? null : note);
    }
  }
}
