package dev.manish.dishpatch.order.api;

import static dev.manish.dishpatch.shared.validation.PlainText.LINES;
import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.order.application.Checkout.PlaceOrder;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.pricing.Fulfillment;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * An order to place.
 *
 * @param fulfillment {@code PICKUP} or {@code DELIVERY}
 * @param delivery where and how to deliver, for delivery only
 * @param lines what to order
 * @param paymentMethod how the customer pays
 * @param tip the tip, in the location's currency; none when left out
 * @param couponCode a store coupon's code, when the customer has one
 * @param specialInstructions a note for the whole order, saved as typed
 * @param guest the guest's details, for an order placed without signing in only
 * @param rewardId the loyalty reward to use, for a signed-in member only; none when left out
 * @param redeemPoints the loyalty points to pay with, for a signed-in member only; none when left
 *     out. Use a reward or points, not both.
 * @param requestedTime when the customer wants it, one of the location's order times; left out for
 *     as soon as possible
 * @param offersByEmail whether the customer ticked that the restaurant may email them its offers;
 *     left out or false changes nothing about an earlier choice
 * @param catering whether it is a catering order, from the location's catering menu and for one of
 *     its catering times; an everyday order when left out
 * @param expectedTotal the total the customer was shown, as a quote gives it; when it is sent and
 *     the order comes to another one, it is refused with {@code ORDER_TOTAL_CHANGED}
 */
@Schema(name = "PlaceOrderRequest")
record PlaceOrderRequest(
    @NotNull Fulfillment fulfillment,
    @Valid OrderDelivery delivery,
    @NotNull @Size(min = 1, max = Cart.MAX_LINES) List<@NotNull @Valid OrderLineRequest> lines,
    @NotNull PaymentMethod paymentMethod,
    @Schema(type = "string") @Digits(integer = 5, fraction = MAX_TIP_DECIMALS) BigDecimal tip,
    @Size(max = 50) @Pattern(regexp = ONE_LINE) String couponCode,
    @Size(max = Cart.MAX_INSTRUCTIONS) @Pattern(regexp = LINES) String specialInstructions,
    @Valid GuestDetails guest,
    UUID rewardId,
    @Min(0) @Max(MAX_REDEEM_POINTS) Integer redeemPoints,
    Instant requestedTime,
    Boolean offersByEmail,
    Boolean catering,
    @Schema(type = "string") @Digits(integer = 10, fraction = 4) BigDecimal expectedTotal) {

  /** Only a catering order takes more than {@value Cart#MAX_QUANTITY} units on a line. */
  @JsonIgnore
  @AssertTrue(
      message =
          "an everyday order takes at most 50 units on each of its lines, a catering order more")
  public boolean isQuantityAllowed() {
    return Boolean.TRUE.equals(catering)
        || lines == null
        || lines.stream().allMatch(line -> line == null || line.quantity() <= Cart.MAX_QUANTITY);
  }

  /** More points than any balance holds, so a larger number is a mistake. */
  static final int MAX_REDEEM_POINTS = 10_000_000;

  /** Wide enough that the pricing rules, which know the currency, name a tip with odd cents. */
  static final int MAX_TIP_DECIMALS = 10;

  PlaceOrder toPlaceOrder(UUID locationId) {
    return new PlaceOrder(
        new Cart(
            locationId,
            fulfillment,
            delivery == null ? null : delivery.toDelivery(),
            lines.stream().map(OrderLineRequest::toLine).toList(),
            requestedTime,
            Boolean.TRUE.equals(catering)),
        paymentMethod,
        tip == null ? BigDecimal.ZERO : tip,
        Optional.ofNullable(couponCode).filter(code -> !code.isBlank()),
        Objects.requireNonNullElse(specialInstructions, ""),
        delivery == null ? null : delivery.instructions(),
        rewardId,
        redeemPoints == null ? 0 : redeemPoints,
        Optional.ofNullable(guest).map(GuestDetails::email),
        Boolean.TRUE.equals(offersByEmail),
        expectedTotal);
  }

  /**
   * One line.
   *
   * @param itemId the menu item
   * @param quantity how many units; at most 50 unless the order is for catering
   * @param choiceIds the modifier choices picked; none when left out
   * @param specialInstructions a note for the kitchen about this item, saved as typed
   */
  @Schema(name = "OrderLineRequest")
  record OrderLineRequest(
      @NotNull UUID itemId,
      @Min(1) @Max(Cart.MAX_CATERING_QUANTITY) int quantity,
      @Size(max = 100) List<@NotNull UUID> choiceIds,
      @Size(max = Cart.MAX_INSTRUCTIONS) @Pattern(regexp = LINES) String specialInstructions) {

    Cart.Line toLine() {
      return new Cart.Line(
          itemId,
          quantity,
          choiceIds == null ? List.of() : choiceIds,
          Objects.requireNonNullElse(specialInstructions, ""));
    }
  }

  /**
   * Where and how to deliver.
   *
   * @param address the street address
   * @param latitude degrees north, when the customer picked a point on the map
   * @param longitude degrees east, when the customer picked a point on the map
   * @param instructions a note for the driver
   */
  @Schema(name = "OrderDeliveryRequest")
  record OrderDelivery(
      @NotNull @Valid OrderAddress address,
      @DecimalMin("-90") @DecimalMax("90") Double latitude,
      @DecimalMin("-180") @DecimalMax("180") Double longitude,
      @Size(max = 500) @Pattern(regexp = LINES) String instructions) {

    Cart.Delivery toDelivery() {
      return new Cart.Delivery(address.toAddress(), latitude, longitude);
    }
  }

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
  @Schema(name = "OrderAddressRequest")
  record OrderAddress(
      @NotBlank @Size(max = 200) @Pattern(regexp = ONE_LINE) String line1,
      @Size(max = 200) @Pattern(regexp = ONE_LINE) String line2,
      @NotBlank @Size(max = 100) @Pattern(regexp = ONE_LINE) String city,
      @NotBlank @Size(max = 100) @Pattern(regexp = ONE_LINE) String region,
      @NotBlank @Size(max = 20) @Pattern(regexp = ONE_LINE) String postalCode,
      @NotBlank @Pattern(regexp = "[A-Z]{2}") @Schema(example = "US") String countryCode) {

    LocationProfiles.Address toAddress() {
      // The location module reads an absent second line as an empty string, never null.
      return new LocationProfiles.Address(
          line1, Objects.requireNonNullElse(line2, ""), city, region, postalCode, countryCode);
    }
  }

  /**
   * Who a guest is, so the restaurant can reach them.
   *
   * @param name the guest's name
   * @param email the guest's email, for the confirmation
   * @param phone the guest's phone number in E.164 form
   */
  @Schema(name = "GuestDetailsRequest")
  record GuestDetails(
      @NotBlank @Size(max = 100) @Pattern(regexp = ONE_LINE) String name,
      @NotBlank @Email @Size(max = 254) String email,
      @NotBlank @Pattern(regexp = "\\+[1-9][0-9]{6,14}") String phone) {}
}
