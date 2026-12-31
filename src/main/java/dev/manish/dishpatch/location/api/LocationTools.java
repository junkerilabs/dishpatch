package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.NamedLocations;
import dev.manish.dishpatch.location.NamedLocations.NamedLocation;
import dev.manish.dishpatch.location.application.PublicLocation;
import dev.manish.dishpatch.location.application.PublicLocation.SpecialDay;
import dev.manish.dishpatch.location.application.PublicLocations;
import dev.manish.dishpatch.location.application.PublicLocations.LocationWithStatus;
import dev.manish.dishpatch.location.application.PublicLocations.OrderableLocation;
import dev.manish.dishpatch.location.domain.BusinessHours;
import dev.manish.dishpatch.location.domain.LocationSettings.PaymentMethods;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.mcp.ToolCaller;
import dev.manish.dishpatch.shared.mcp.ToolText;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** What a chat assistant may ask about a location's hours and ordering (KAN-397). */
@Component
public class LocationTools {

  private static final int MOST_LOCATIONS = 20;
  private static final String CLOSED = "closed";

  private final ToolCaller caller;
  private final NamedLocations locations;
  private final PublicLocations publicLocations;
  private final Clock clock;

  /**
   * Creates the tools.
   *
   * @param caller whom they answer
   * @param locations finds the locations by name
   * @param publicLocations reads their hours and settings
   * @param clock the current time
   */
  LocationTools(
      ToolCaller caller, NamedLocations locations, PublicLocations publicLocations, Clock clock) {
    this.caller = caller;
    this.locations = locations;
    this.publicLocations = publicLocations;
    this.clock = clock;
  }

  /**
   * When a location is open and how it takes orders.
   *
   * @param location only this location
   * @param date a day to tell the hours of
   * @return the locations
   */
  @McpTool(
      name = "dishpatch_get_location",
      title = "Opening hours and ordering",
      description =
          "Tells whether a location takes online orders now, when it next opens or closes, its"
              + " weekly hours, holidays and other special days in the next month, whether online"
              + " ordering is paused, and how guests can order and pay. Give a date to get the"
              + " hours of that day.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Opening hours and ordering",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public LocationsAnswer getLocation(
      @McpToolParam(
              required = false,
              description = "The name of one location. Leave it out for all of the person's.")
          @Nullable String location,
      @McpToolParam(required = false, description = "A day to get the hours of, like 2026-12-31.")
          @Nullable LocalDate date) {
    List<NamedLocation> chosen = locations.choose(caller.person(), location);
    Instant now = clock.instant();
    return new LocationsAnswer(
        chosen.stream()
            .limit(MOST_LOCATIONS)
            .map(place ->
                LocationDetail.of(place.name(), publicLocations.get(place.id()), date, now))
            .toList(),
        Math.max(0, chosen.size() - MOST_LOCATIONS));
  }

  /**
   * Some locations.
   *
   * @param locations the locations, by name
   * @param locationsLeftOut how many more there are; name one to see it
   */
  public record LocationsAnswer(List<LocationDetail> locations, int locationsLeftOut) {}

  /**
   * One location.
   *
   * @param name its name
   * @param city where it is
   * @param timeZone the zone of its times
   * @param timeNow what its clock shows now
   * @param takesOnlineOrdersNow whether an order placed on the website now is taken
   * @param onlineOrderingPaused whether staff paused online ordering
   * @param closedEarlyUntil when an early closure ends; left out when there is none
   * @param nextOpening when it next takes orders; left out when it does now, or not within a month
   * @param nextClosing when the doors next close; left out when that is not within a month
   * @param dayAsked the hours of the day asked about; left out when none was
   * @param weeklyHours the usual week; a day that is not listed is closed
   * @param specialDays holidays and other days with their own hours, in the next month
   * @param orderTypes what guests can order online
   * @param minutesToPrepare how long pickup orders usually take
   * @param minimumOrder the smallest order taken
   * @param deliveryFee what delivery usually costs; left out when it doesn't deliver
   * @param waysToPay how guests can pay online orders now
   * @param daysAheadToOrder how far ahead guests can order; 0 when only for right away
   */
  public record LocationDetail(
      String name,
      String city,
      String timeZone,
      String timeNow,
      boolean takesOnlineOrdersNow,
      boolean onlineOrderingPaused,
      @Nullable String closedEarlyUntil,
      @Nullable String nextOpening,
      @Nullable String nextClosing,
      @Nullable DayAsked dayAsked,
      List<String> weeklyHours,
      List<Special> specialDays,
      List<Fulfillment> orderTypes,
      long minutesToPrepare,
      String minimumOrder,
      @Nullable String deliveryFee,
      List<String> waysToPay,
      int daysAheadToOrder) {

    static LocationDetail of(
        String name, OrderableLocation orderable, @Nullable LocalDate date, Instant now) {
      LocationWithStatus status = orderable.view();
      PublicLocation location = status.location();
      OrderingRules rules = location.rules();
      return new LocationDetail(
          name,
          location.address().city(),
          location.timeZone().getId(),
          ToolText.time(now, location.timeZone()),
          status.openNow(),
          !location.acceptingOrders(),
          at(location.closedUntil(), location, now),
          at(status.nextOpening(), location, now),
          at(status.nextClosing(), location, now),
          date == null ? null : DayAsked.of(date, location, status.today()),
          location.weeklyHours().stream()
              .sorted(
                  Comparator.comparing(OpeningWindow::day).thenComparing(OpeningWindow::opensAt))
              .map(window -> "%s %s".formatted(window.day(), hours(window)))
              .toList(),
          location.specialHours().stream()
              .filter(day -> !day.date().isBefore(status.today()))
              .sorted(Comparator.comparing(SpecialDay::date))
              .map(Special::of)
              .toList(),
          Stream.of(Fulfillment.values()).filter(rules::offers).toList(),
          rules.preparation(Fulfillment.PICKUP).toMinutes(),
          ToolText.money(rules.minOrderAmount(), location.currency()),
          rules.acceptsDelivery() ? money(rules.deliveryFee(), location) : null,
          waysToPay(orderable.payments().methods()),
          location.settings().scheduledOrders().enabled()
              ? location.settings().scheduledOrders().daysAhead()
              : 0);
    }

    private static String money(BigDecimal amount, PublicLocation location) {
      return ToolText.money(amount, location.currency());
    }

    /** A closure that is over says nothing about now. */
    private static @Nullable String at(
        @Nullable Instant time, PublicLocation location, Instant now) {
      return time == null || time.isBefore(now) ? null : ToolText.time(time, location.timeZone());
    }

    private static List<String> waysToPay(PaymentMethods methods) {
      return Stream.of(
              methods.online() ? "card online" : null,
              methods.cashOnPickup() ? "cash at pickup" : null,
              methods.cashOnDelivery() ? "cash on delivery" : null)
          .filter(Objects::nonNull)
          .toList();
    }
  }

  /**
   * The hours of a day asked about.
   *
   * @param date the day
   * @param hours when it is open, or that it is closed
   * @param basis whether these are the day's own hours or the usual ones of its weekday
   */
  public record DayAsked(String date, String hours, String basis) {

    static DayAsked of(LocalDate date, PublicLocation location, LocalDate today) {
      Optional<SpecialDay> special =
          location.specialHours().stream().filter(day -> day.date().equals(date)).findFirst();
      if (special.isPresent()) {
        return new DayAsked(
            date.toString(), Special.of(special.get()).hours(), "special hours set for this day");
      }
      List<String> windows =
          location.weeklyHours().stream()
              .filter(window -> window.day() == date.getDayOfWeek())
              .sorted(Comparator.comparing(OpeningWindow::opensAt))
              .map(LocationTools::hours)
              .toList();
      boolean known =
          !date.isBefore(today) && !date.isAfter(today.plusDays(BusinessHours.LOOKAHEAD_DAYS));
      return new DayAsked(
          date.toString(),
          windows.isEmpty() ? CLOSED : String.join(" and ", windows),
          known
              ? "the usual hours of this weekday; no special hours are set for this day"
              : "the usual hours of this weekday now; special hours can only be read from today to"
                  + " a month ahead, so this day may have been or be different");
    }
  }

  /**
   * A day with its own hours.
   *
   * @param date the day
   * @param hours when it is open, or that it is closed
   * @param note why; left out when nobody said
   */
  public record Special(String date, String hours, @Nullable String note) {

    static Special of(SpecialDay day) {
      return new Special(
          day.date().toString(),
          day.window() == null ? CLOSED : LocationTools.hours(day.window()),
          day.note());
    }
  }

  private static String hours(OpeningWindow window) {
    return "%s to %s".formatted(window.opensAt(), window.closesAt());
  }
}
