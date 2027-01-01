package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.api.LocationSummaryResponse.AddressResponse;
import dev.manish.dishpatch.location.api.LocationSummaryResponse.CoordinatesResponse;
import dev.manish.dishpatch.location.application.PublicLocation;
import dev.manish.dishpatch.location.application.PublicLocations.LocationWithStatus;
import dev.manish.dishpatch.location.application.PublicLocations.OrderableLocation;
import dev.manish.dishpatch.location.domain.LocationSettings;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.shared.Money;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

/**
 * A location as the storefront shows it before an order: contact details, hours, the amounts
 * checkout charges and the payment and tip options. Amounts are in the location's currency.
 *
 * @param id the location id
 * @param slug the URL name
 * @param name the name customers read
 * @param description a short text, left out when there is none
 * @param imageUrl the photo's {@code https} address, left out when there is none
 * @param address the street address
 * @param phone the phone number in E.164 form
 * @param email the contact email, left out when there is none
 * @param coordinates where it is on the map, left out before geocoding
 * @param timeZone the IANA zone its hours are in
 * @param currency the ISO 4217 currency of its prices
 * @param openNow whether an order placed now is taken
 * @param paused whether staff paused online orders (KAN-497)
 * @param nextOpening when it next takes orders, left out while open or when not within a month
 * @param nextClosing when the doors next close, left out when it does not open within a month, or
 *     does not close within one, as when it is open around the clock
 * @param acceptsPickup whether customers may collect orders
 * @param acceptsDelivery whether it delivers
 * @param cateringInquiries whether customers may send catering inquiries
 * @param taxRate the tax rate as a decimal fraction
 * @param restaurantFee the fee added to every order
 * @param deliveryFee the delivery fee where no delivery zone sets its own
 * @param minOrderAmount the smallest subtotal taken
 * @param pickupMinOrderAmount the smallest pickup subtotal, left out when the general one applies
 * @param deliveryMinOrderAmount the smallest delivery subtotal, left out when the general one
 *     applies
 * @param preparationMinutes how long an order usually takes
 * @param pickupPreparationMinutes preparation time for pickup, left out when the general one
 *     applies
 * @param deliveryPreparationMinutes preparation time for delivery, left out when the general one
 *     applies
 * @param paymentMethods how customers may pay now; {@code online} is also false while the location
 *     cannot take card payments, whatever its settings say
 * @param cardPayment what Stripe.js needs to collect the card before the order is placed; left out
 *     exactly when {@code paymentMethods.online} is false
 * @param tips the tip options at checkout
 * @param socialLinks the location's pages elsewhere
 * @param scheduledOrders whether guests may order for a later time, and how many days ahead
 * @param weeklyHours the weekly opening windows in local time; a day with none is closed
 * @param specialHours dates in the coming month whose hours replace the weekly ones
 */
@Schema(name = "Location")
public record LocationResponse(
    UUID id,
    String slug,
    String name,
    String description,
    String imageUrl,
    AddressResponse address,
    String phone,
    String email,
    CoordinatesResponse coordinates,
    @Schema(example = "America/New_York") String timeZone,
    @Schema(type = "string", example = "USD") Currency currency,
    boolean openNow,
    @Schema(
            description =
                "Whether staff paused online orders, whatever the opening hours; nextOpening then"
                    + " says when they start again, and is left out when nobody said when")
        boolean paused,
    Instant nextOpening,
    @Schema(
            description =
                "When the doors next close. Left out when the location does not open within a"
                    + " month, and when it is open and does not close within one, as when it is"
                    + " open around the clock")
        Instant nextClosing,
    boolean acceptsPickup,
    boolean acceptsDelivery,
    boolean cateringInquiries,
    @Schema(type = "string", example = "0.08875") BigDecimal taxRate,
    Money restaurantFee,
    Money deliveryFee,
    Money minOrderAmount,
    Money pickupMinOrderAmount,
    Money deliveryMinOrderAmount,
    int preparationMinutes,
    Integer pickupPreparationMinutes,
    Integer deliveryPreparationMinutes,
    LocationSettings.PaymentMethods paymentMethods,
    CardPaymentResponse cardPayment,
    LocationSettings.Tips tips,
    LocationSettings.SocialLinks socialLinks,
    LocationSettings.ScheduledOrders scheduledOrders,
    List<WindowResponse> weeklyHours,
    List<SpecialDayResponse> specialHours) {

  static LocationResponse of(OrderableLocation orderable) {
    LocationWithStatus view = orderable.view();
    PublicLocation location = view.location();
    OrderingRules rules = location.rules();
    Currency currency = location.currency();
    return new LocationResponse(
        location.id(),
        location.slug(),
        location.name(),
        location.description(),
        location.imageUrl(),
        AddressResponse.of(location.address()),
        location.phone(),
        location.email(),
        CoordinatesResponse.of(location),
        location.timeZone().getId(),
        currency,
        view.openNow(),
        view.paused(),
        view.nextOpening(),
        view.nextClosing(),
        rules.acceptsPickup(),
        rules.acceptsDelivery(),
        location.cateringInquiries(),
        rules.taxRate(),
        money(rules.restaurantFee(), currency),
        money(rules.deliveryFee(), currency),
        money(rules.minOrderAmount(), currency),
        money(rules.pickupMinOrderAmount(), currency),
        money(rules.deliveryMinOrderAmount(), currency),
        rules.preparationMinutes(),
        rules.pickupPreparationMinutes(),
        rules.deliveryPreparationMinutes(),
        orderable.payments().methods(),
        CardPaymentResponse.of(orderable),
        location.settings().tips(),
        location.settings().socialLinks(),
        location.settings().scheduledOrders(),
        location.weeklyHours().stream().map(WindowResponse::of).toList(),
        location.specialHours().stream()
            .filter(day -> !day.date().isBefore(view.today()))
            .map(SpecialDayResponse::of)
            .toList());
  }

  private static Money money(BigDecimal amount, Currency currency) {
    return amount == null ? null : new Money(amount, currency);
  }

  /**
   * What the checkout page starts Stripe.js and Elements with, before an order exists (KAN-338).
   *
   * @param publishableKey the platform's Stripe.js key
   * @param stripeAccount the restaurant's connected account; Stripe.js starts with {@code
   *     Stripe(publishableKey, {stripeAccount})}
   * @param allowedPaymentMethodTypes the Elements option of the same name, left out when the option
   *     should be too; the order's payment is created with the same types
   */
  @Schema(name = "LocationCardPayment")
  public record CardPaymentResponse(
      @Schema(description = "The platform's Stripe.js key") String publishableKey,
      @Schema(
              description =
                  "The restaurant's connected account, passed to Stripe.js as stripeAccount")
          String stripeAccount,
      @Schema(
              description =
                  "Passed to Elements as allowedPaymentMethodTypes; left out when Stripe chooses"
                      + " the payment methods",
              example = "[\"card\"]")
          List<String> allowedPaymentMethodTypes) {

    static CardPaymentResponse of(OrderableLocation orderable) {
      return orderable
          .payments()
          .card()
          .map(card ->
              new CardPaymentResponse(
                  card.publishableKey(),
                  card.stripeAccount(),
                  orderable.cardsOnly() ? List.of("card") : null))
          .orElse(null);
    }
  }

  /**
   * One weekly opening window. A close time at or before the open time runs past midnight; 00:00
   * closes at the end of the day.
   *
   * @param day the day it starts on
   * @param opensAt the local open time
   * @param closesAt the local close time
   */
  @Schema(name = "OpeningWindow")
  public record WindowResponse(
      DayOfWeek day,
      @Schema(type = "string", example = "09:00:00") LocalTime opensAt,
      @Schema(type = "string", example = "17:00:00") LocalTime closesAt) {

    static WindowResponse of(OpeningWindow window) {
      return new WindowResponse(window.day(), window.opensAt(), window.closesAt());
    }
  }

  /**
   * Hours for one date that replace the weekly hours. Both times are left out when the location is
   * closed all day.
   *
   * @param date the local date
   * @param opensAt the local open time, left out when closed
   * @param closesAt the local close time, left out when closed
   * @param note why, left out when there is none
   */
  @Schema(name = "SpecialHours")
  public record SpecialDayResponse(
      LocalDate date,
      @Schema(type = "string", example = "11:00:00") LocalTime opensAt,
      @Schema(type = "string", example = "15:00:00") LocalTime closesAt,
      String note) {

    static SpecialDayResponse of(PublicLocation.SpecialDay day) {
      OpeningWindow window = day.window();
      return new SpecialDayResponse(
          day.date(),
          window == null ? null : window.opensAt(),
          window == null ? null : window.closesAt(),
          day.note());
    }
  }
}
