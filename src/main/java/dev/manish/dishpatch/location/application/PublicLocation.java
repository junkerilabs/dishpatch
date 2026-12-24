package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.BusinessHours;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationSettings;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.domain.ScheduledTimes;
import dev.manish.dishpatch.location.domain.SpecialHours;
import dev.manish.dishpatch.pricing.Fulfillment;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * What the storefront may know about a location: an unchangeable copy safe to cache and share
 * between requests. Whether it is open is worked out from it on every request, never cached.
 *
 * @param id the location id
 * @param slug the URL name
 * @param name the name customers read
 * @param description a short text, or null
 * @param imageUrl the photo's address, or {@code null}
 * @param address the street address
 * @param phone the phone number in E.164 form
 * @param email the contact email, or null
 * @param latitude degrees north, or null before geocoding
 * @param longitude degrees east, or null before geocoding
 * @param timeZone the zone its hours are in
 * @param currency the currency prices are in
 * @param rules the numbers checkout reads
 * @param settings the storefront options
 * @param acceptingOrders false while online ordering is paused
 * @param cateringInquiries whether customers may send catering inquiries
 * @param closedUntil the end of an early closure, or null
 * @param weeklyHours the weekly windows
 * @param specialHours the special dates around the time the copy was made
 */
public record PublicLocation(
    UUID id,
    String slug,
    String name,
    String description,
    String imageUrl,
    PostalAddress address,
    String phone,
    String email,
    BigDecimal latitude,
    BigDecimal longitude,
    ZoneId timeZone,
    Currency currency,
    OrderingRules rules,
    LocationSettings settings,
    boolean acceptingOrders,
    boolean cateringInquiries,
    Instant closedUntil,
    List<OpeningWindow> weeklyHours,
    List<SpecialDay> specialHours) {

  /** Copies the lists so the record stays unchangeable. */
  public PublicLocation {
    weeklyHours = List.copyOf(weeklyHours);
    specialHours = List.copyOf(specialHours);
  }

  /**
   * Copies a location and the special hours loaded with it.
   *
   * @param location the location
   * @param special its special hours around today
   * @return the copy
   */
  static PublicLocation of(Location location, Collection<SpecialHours> special) {
    return new PublicLocation(
        location.getId(),
        location.getSlug(),
        location.getName(),
        location.getDescription().orElse(null),
        location.getImageUrl().orElse(null),
        location.getAddress(),
        location.getPhone(),
        location.getEmail().orElse(null),
        location.getPoint().map(point -> BigDecimal.valueOf(point.getY())).orElse(null),
        location.getPoint().map(point -> BigDecimal.valueOf(point.getX())).orElse(null),
        location.getTimeZone(),
        location.getCurrency(),
        location.getOrderingRules(),
        location.getSettings(),
        location.isAcceptingOrders(),
        location.isCateringInquiries(),
        location.getClosedUntil().orElse(null),
        location.getWeeklyHours(),
        special.stream()
            .map(day ->
                new SpecialDay(
                    day.getDate(), day.window().orElse(null), day.getNote().orElse(null)))
            .toList());
  }

  /**
   * The business hours, to ask whether the location is open.
   *
   * @return the hours
   */
  public BusinessHours hours() {
    Map<LocalDate, Optional<OpeningWindow>> special =
        specialHours.stream()
            .collect(Collectors.toMap(SpecialDay::date, day -> Optional.ofNullable(day.window())));
    return new BusinessHours(
        timeZone,
        weeklyHours,
        special,
        Duration.ofMinutes(rules.lastOrderBufferMinutes()),
        Objects.requireNonNullElse(closedUntil, BusinessHours.NOT_CLOSED),
        acceptingOrders);
  }

  /**
   * The later times a guest can order for (KAN-298).
   *
   * @param fulfillment pickup or delivery
   * @param now the moment the guest is choosing at
   * @return the times
   */
  public ScheduledTimes scheduledTimes(Fulfillment fulfillment, Instant now) {
    return new ScheduledTimes(
        hours(), timeZone, settings.scheduledOrders(), rules.preparation(fulfillment), now);
  }

  /**
   * Hours for one date that replace the weekly hours.
   *
   * @param date the local date
   * @param window the window that day, or null when closed all day
   * @param note why, or null
   */
  public record SpecialDay(LocalDate date, OpeningWindow window, String note) {}
}
