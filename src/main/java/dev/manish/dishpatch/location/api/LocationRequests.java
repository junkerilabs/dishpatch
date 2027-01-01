package dev.manish.dishpatch.location.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.location.application.LocationDetails;
import dev.manish.dishpatch.location.application.NewLocation;
import dev.manish.dishpatch.location.domain.LocationSettings;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.shared.validation.Phone;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** The request bodies of the staff location endpoints. */
final class LocationRequests {

  private LocationRequests() {}

  /**
   * A street address.
   *
   * @param line1 street and number
   * @param line2 suite or unit, or null
   * @param city the city or town
   * @param region the state or region
   * @param postalCode the ZIP or postal code
   * @param countryCode the ISO 3166-1 alpha-2 country code
   */
  @Schema(name = "AddressRequest")
  record AddressRequest(
      @NotBlank @Size(max = 200) String line1,
      @Size(max = 200) String line2,
      @NotBlank @Size(max = 100) String city,
      @NotBlank @Size(max = 100) String region,
      @NotBlank @Size(max = 20) String postalCode,
      @NotBlank @Pattern(regexp = "[A-Z]{2}") @Schema(example = "US") String countryCode) {

    PostalAddress toAddress() {
      return new PostalAddress(line1, line2, city, region, postalCode, countryCode);
    }
  }

  /**
   * Opens a location.
   *
   * @param slug the URL name, unique in the restaurant
   * @param name the name customers read
   * @param address the street address
   * @param phone the phone number in E.164 form
   * @param timeZone the IANA zone its hours are in
   * @param currency the ISO 4217 currency code of its prices
   * @param orderPrefix the text order numbers start with
   */
  @Schema(name = "CreateLocationRequest")
  record CreateLocationRequest(
      @NotBlank @Pattern(regexp = "[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")
          @Schema(example = "main-street")
          String slug,
      @NotBlank @Size(max = 200) String name,
      @NotNull @Valid AddressRequest address,
      @NotNull @Phone @Schema(example = "+12125550123") String phone,
      @NotBlank @Size(max = 64) @Schema(example = "America/New_York") String timeZone,
      @NotBlank @Pattern(regexp = "[A-Z]{3}") @Schema(example = "USD") String currency,
      @NotBlank @Size(max = 20) @Schema(example = "MS-") String orderPrefix) {

    NewLocation toNewLocation() {
      return new NewLocation(
          slug, name, address.toAddress(), phone, timeZone, currency, orderPrefix);
    }
  }

  /**
   * Replaces a location's editable details. Amounts are decimal strings in the location's currency.
   *
   * @param name the name customers read
   * @param description a short text, or null
   * @param address the street address
   * @param phone the phone number in E.164 form
   * @param email the contact email, or null
   * @param timeZone the IANA zone its hours are in
   * @param taxRate the tax rate as a fraction, from 0 to 1
   * @param restaurantFee the fee added to every order
   * @param deliveryFee the default delivery fee
   * @param minOrderAmount the smallest subtotal taken
   * @param pickupMinOrderAmount the smallest pickup subtotal, or null for the general one
   * @param deliveryMinOrderAmount the smallest delivery subtotal, or null for the general one
   * @param preparationMinutes how long an order usually takes, 1 to 1440
   * @param pickupPreparationMinutes pickup preparation time, or null for the general one
   * @param deliveryPreparationMinutes delivery preparation time, or null for the general one
   * @param lastOrderBufferMinutes how long before closing orders stop, 0 to 240
   * @param acceptsPickup whether customers may collect orders
   * @param acceptsDelivery whether the location delivers
   * @param acceptingOrders false to pause online ordering
   * @param autoAcceptOrders whether new orders are accepted without staff, card orders once paid;
   *     leave it out to keep the current choice
   * @param cateringInquiries whether customers may send catering inquiries; leave it out to keep
   *     the current choice
   * @param paymentMethods how customers may pay
   * @param tips the tip options
   * @param socialLinks the location's pages elsewhere
   * @param sendOrderEmails whether customers get order emails
   * @param termsOfService the terms in plain text, or null
   * @param privacyPolicy the privacy policy in plain text, or null
   * @param scheduledOrders whether guests may order for a later time; off when left out
   */
  @Schema(name = "UpdateLocationRequest")
  record UpdateLocationRequest(
      @NotBlank @Size(max = 200) String name,
      @Size(max = 2000) String description,
      @NotNull @Valid AddressRequest address,
      @NotNull @Phone String phone,
      @Email @Size(max = 254) String email,
      @NotBlank @Size(max = 64) String timeZone,
      @Schema(type = "string", example = "0.08875")
          @NotNull @PositiveOrZero @Max(1) @Digits(integer = 1, fraction = 5) BigDecimal taxRate,
      @NotNull @DecimalMin("0") @Digits(integer = 10, fraction = 2) @Schema(type = "string")
          BigDecimal restaurantFee,
      @NotNull @DecimalMin("0") @Digits(integer = 10, fraction = 2) @Schema(type = "string")
          BigDecimal deliveryFee,
      @NotNull @DecimalMin("0") @Digits(integer = 10, fraction = 2) @Schema(type = "string")
          BigDecimal minOrderAmount,
      @DecimalMin("0") @Digits(integer = 10, fraction = 2) @Schema(type = "string")
          BigDecimal pickupMinOrderAmount,
      @DecimalMin("0") @Digits(integer = 10, fraction = 2) @Schema(type = "string")
          BigDecimal deliveryMinOrderAmount,
      @Min(1) @Max(1440) int preparationMinutes,
      @Min(1) @Max(1440) Integer pickupPreparationMinutes,
      @Min(1) @Max(1440) Integer deliveryPreparationMinutes,
      @Min(0) @Max(240) int lastOrderBufferMinutes,
      boolean acceptsPickup,
      boolean acceptsDelivery,
      boolean acceptingOrders,
      @Schema(
              description =
                  "Accept new orders without staff, card orders once paid. Left out, the current"
                      + " choice stays.")
          Boolean autoAcceptOrders,
      @Schema(
              description =
                  "Let customers send catering inquiries. Off to start with; left out, the current"
                      + " choice stays.")
          Boolean cateringInquiries,
      @NotNull LocationSettings.PaymentMethods paymentMethods,
      @NotNull @Valid TipsRequest tips,
      @NotNull @Valid SocialLinksRequest socialLinks,
      @Schema(
              description =
                  "Email customers about their orders: placed, accepted, ready, on its way, a new"
                      + " time, a reminder and cancelled. A receipt that staff send goes out either"
                      + " way.")
          boolean sendOrderEmails,
      @Size(max = 100000) String termsOfService,
      @Size(max = 100000) String privacyPolicy,
      @Valid ScheduledOrdersRequest scheduledOrders) {

    LocationDetails toDetails() {
      return new LocationDetails(
          name,
          description,
          address.toAddress(),
          phone,
          email,
          timeZone,
          new OrderingRules(
              taxRate,
              restaurantFee,
              deliveryFee,
              minOrderAmount,
              pickupMinOrderAmount,
              deliveryMinOrderAmount,
              preparationMinutes,
              pickupPreparationMinutes,
              deliveryPreparationMinutes,
              lastOrderBufferMinutes,
              acceptsPickup,
              acceptsDelivery),
          new LocationSettings(
              paymentMethods,
              new LocationSettings.Tips(tips.enabled(), tips.percentages()),
              new LocationSettings.SocialLinks(
                  socialLinks.website(),
                  socialLinks.facebook(),
                  socialLinks.instagram(),
                  socialLinks.x()),
              sendOrderEmails,
              scheduledOrders == null
                  ? LocationSettings.ScheduledOrders.OFF
                  : scheduledOrders.settings()),
          acceptingOrders,
          autoAcceptOrders,
          cateringInquiries,
          termsOfService,
          privacyPolicy);
    }
  }

  /**
   * How much staff may take off an order without a manager.
   *
   * @param percent the percent of the food and drink, from 0 to 100
   */
  @Schema(name = "StaffDiscountLimitRequest")
  record StaffDiscountLimitRequest(
      @Schema(type = "string", example = "10")
          @NotNull @Min(0) @Max(100) @Digits(integer = 3, fraction = 2) BigDecimal percent) {}

  /**
   * Whether staff need a manager to take a dish off an order once the kitchen has it.
   *
   * @param needed true when they do
   */
  @Schema(name = "TakeOffApprovalRequest")
  record TakeOffApprovalRequest(@NotNull Boolean needed) {}

  /**
   * Orders for a later time.
   *
   * @param enabled whether guests may ask for a later time
   * @param daysAhead how many days after today the last date they may ask for is, 1 to 30; 14 when
   *     left out
   */
  @Schema(name = "ScheduledOrdersRequest")
  record ScheduledOrdersRequest(
      boolean enabled,
      @Min(1) @Max(LocationSettings.ScheduledOrders.MAX_DAYS_AHEAD) Integer daysAhead) {

    LocationSettings.ScheduledOrders settings() {
      return new LocationSettings.ScheduledOrders(
          enabled,
          Objects.requireNonNullElse(daysAhead, LocationSettings.ScheduledOrders.OFF.daysAhead()));
    }
  }

  /**
   * Tip options.
   *
   * @param enabled whether customers can add a tip
   * @param percentages up to six suggested percentages, each 1 to 100
   */
  @Schema(name = "TipsRequest")
  record TipsRequest(
      boolean enabled,
      @NotNull @Size(max = 6) List<@NotNull @Min(1) @Max(100) Integer> percentages) {}

  /**
   * The location's pages elsewhere, each an https URL or null.
   *
   * @param website its own site
   * @param facebook its Facebook page
   * @param instagram its Instagram profile
   * @param x its X profile
   */
  @Schema(name = "SocialLinksRequest")
  record SocialLinksRequest(
      @Size(max = 500) @Pattern(regexp = "https://\\S+") String website,
      @Size(max = 500) @Pattern(regexp = "https://\\S+") String facebook,
      @Size(max = 500) @Pattern(regexp = "https://\\S+") String instagram,
      @Size(max = 500) @Pattern(regexp = "https://\\S+") String x) {}

  /**
   * One weekly window. A close time at or before the open time runs past midnight; 00:00 to 00:00
   * is the whole day.
   *
   * @param day the day it starts on
   * @param opensAt the local open time
   * @param closesAt the local close time
   */
  @Schema(name = "OpeningWindowRequest")
  record WindowRequest(
      @NotNull DayOfWeek day,
      @NotNull @Schema(type = "string", example = "09:00:00") LocalTime opensAt,
      @NotNull @Schema(type = "string", example = "17:00:00") LocalTime closesAt) {

    OpeningWindow toWindow() {
      return new OpeningWindow(day, opensAt, closesAt);
    }

    /**
     * A window must have a length; only 00:00 to 00:00, the whole day, opens and closes at once.
     */
    @JsonIgnore
    @jakarta.validation.constraints.AssertTrue(
        message = "must open and close at different times, or 00:00 to 00:00 for all day")
    public boolean isOpenForSomeTime() {
      return opensAt == null
          || closesAt == null
          || !opensAt.equals(closesAt)
          || opensAt.equals(LocalTime.MIDNIGHT);
    }
  }

  /**
   * The whole week of opening hours. A day with no window is closed.
   *
   * @param windows up to 21 windows
   */
  @Schema(name = "WeeklyHoursRequest")
  record WeeklyHoursRequest(@NotNull @Size(max = 21) List<@NotNull @Valid WindowRequest> windows) {

    /** Two windows that open at the same moment are one window, or a slip. */
    @JsonIgnore
    @jakarta.validation.constraints.AssertTrue(
        message = "must not open twice at the same time on one day")
    public boolean isEachOpeningOnce() {
      return windows == null
          || windows.stream()
              .filter(Objects::nonNull)
              .map(window -> Arrays.asList(window.day(), window.opensAt()))
              .allMatch(new HashSet<>()::add);
    }
  }

  /**
   * Hours for one date. Leave both times out to close all day.
   *
   * @param opensAt the local open time, or null when closed
   * @param closesAt the local close time, or null when closed
   * @param note why, for customers, or null
   */
  @Schema(name = "SpecialHoursRequest")
  record SpecialHoursRequest(
      @Schema(type = "string", example = "11:00:00") LocalTime opensAt,
      @Schema(type = "string", example = "15:00:00") LocalTime closesAt,
      @Size(max = 200) String note) {

    /** Both times or neither: a closed day has none. */
    @JsonIgnore
    @jakarta.validation.constraints.AssertTrue(
        message = "give both times, or neither to close all day")
    public boolean isBothTimesOrNeither() {
      return (opensAt == null) == (closesAt == null);
    }

    /** A window must have a length, as on the weekly hours. */
    @JsonIgnore
    @jakarta.validation.constraints.AssertTrue(
        message = "must open and close at different times, or 00:00 to 00:00 for all day")
    public boolean isOpenForSomeTime() {
      return opensAt == null
          || closesAt == null
          || !opensAt.equals(closesAt)
          || opensAt.equals(LocalTime.MIDNIGHT);
    }
  }

  /**
   * Closes a location early.
   *
   * @param until when it reopens, at most a week ahead; leave it out to close for the rest of the
   *     location's day
   */
  @Schema(name = "ClosureRequest")
  record ClosureRequest(Instant until) {}
}
