package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationSettings;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

/**
 * Everything staff edit on a location, copied inside the transaction that loaded it.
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
 * @param orderPrefix the text order numbers start with
 * @param rules the numbers checkout reads
 * @param settings the storefront options
 * @param acceptingOrders false while online ordering is paused
 * @param autoAcceptOrders false when staff accept each new order
 * @param cateringInquiries whether customers may send catering inquiries
 * @param staffDiscountLimit the percent staff may take off an order without a manager
 * @param takingOffNeedsManager whether staff need a manager to take a dish off once the kitchen has
 *     it
 * @param closedUntil the end of an early closure, or null
 * @param termsOfService the terms in plain text, or null
 * @param privacyPolicy the privacy policy in plain text, or null
 * @param weeklyHours the weekly windows
 * @param version the optimistic-lock version, for the {@code ETag}
 */
public record AdminLocation(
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
    String orderPrefix,
    OrderingRules rules,
    LocationSettings settings,
    boolean acceptingOrders,
    boolean autoAcceptOrders,
    boolean cateringInquiries,
    BigDecimal staffDiscountLimit,
    boolean takingOffNeedsManager,
    Instant closedUntil,
    String termsOfService,
    String privacyPolicy,
    List<OpeningWindow> weeklyHours,
    long version) {

  /** Copies the hours so the record stays unchangeable. */
  public AdminLocation {
    weeklyHours = List.copyOf(weeklyHours);
  }

  static AdminLocation of(Location location) {
    return new AdminLocation(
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
        location.getOrderPrefix(),
        location.getOrderingRules(),
        location.getSettings(),
        location.isAcceptingOrders(),
        location.isAutoAcceptOrders(),
        location.isCateringInquiries(),
        location.getStaffDiscountLimit(),
        location.isTakingOffNeedsManager(),
        location.getClosedUntil().orElse(null),
        location.getTermsOfService().orElse(null),
        location.getPrivacyPolicy().orElse(null),
        location.getWeeklyHours(),
        location.getVersion());
  }
}
