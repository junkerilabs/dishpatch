package dev.manish.dishpatch.cart.api;

import static dev.manish.dishpatch.shared.validation.PlainText.LINES;
import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.pricing.Fulfillment;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A cart to check.
 *
 * @param fulfillment {@code PICKUP} or {@code DELIVERY}
 * @param delivery where to deliver, for delivery only
 * @param lines what to order
 * @param requestedTime when the customer wants it, one of the location's order times; left out for
 *     as soon as possible
 * @param catering whether it is a catering order, from the location's catering menu and for one of
 *     its catering times; an everyday order when left out
 */
@Schema(name = "CartCheckRequest")
record CartCheckRequest(
    @NotNull Fulfillment fulfillment,
    @Valid CartDelivery delivery,
    @NotNull @Size(min = 1, max = Cart.MAX_LINES) List<@NotNull @Valid CartLine> lines,
    Instant requestedTime,
    Boolean catering) {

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

  /**
   * The cart the checks take.
   *
   * @param locationId the location
   * @return the cart
   */
  Cart toCart(UUID locationId) {
    return new Cart(
        locationId,
        fulfillment,
        delivery == null ? null : delivery.toDelivery(),
        lines.stream().map(CartLine::toLine).toList(),
        requestedTime,
        Boolean.TRUE.equals(catering));
  }

  /**
   * One line.
   *
   * @param itemId the menu item
   * @param quantity how many units; at most 50 unless the order is for catering
   * @param choiceIds the modifier choices picked; none when left out
   * @param specialInstructions a note for the kitchen, saved as typed
   */
  @Schema(name = "CartLineRequest")
  record CartLine(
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
   * Where to deliver: a point, an address, or both. The address decides the delivery zone whenever
   * it is given, and an order always has one.
   *
   * @param point a point on the map, used only without an address
   * @param address a street address
   */
  @Schema(name = "CartDeliveryRequest")
  record CartDelivery(@Valid CartPoint point, @Valid CartAddress address) {

    Cart.Delivery toDelivery() {
      return new Cart.Delivery(
          address == null ? null : address.toAddress(),
          point == null ? null : point.latitude(),
          point == null ? null : point.longitude());
    }
  }

  /**
   * A point on the map.
   *
   * @param latitude degrees north, from -90 to 90
   * @param longitude degrees east, from -180 to 180
   */
  @Schema(name = "CartPointRequest")
  record CartPoint(
      @NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude,
      @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude) {}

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
  @Schema(name = "CartAddressRequest")
  record CartAddress(
      @NotBlank @Size(max = 200) @Pattern(regexp = ONE_LINE) String line1,
      @Size(max = 200) @Pattern(regexp = ONE_LINE) String line2,
      @NotBlank @Size(max = 100) @Pattern(regexp = ONE_LINE) String city,
      @NotBlank @Size(max = 100) @Pattern(regexp = ONE_LINE) String region,
      @NotBlank @Size(max = 20) @Pattern(regexp = ONE_LINE) String postalCode,
      @NotBlank @Pattern(regexp = "[A-Z]{2}") @Schema(example = "US") String countryCode) {

    /** The address the location's delivery check reads; a left-out second line is empty. */
    LocationProfiles.Address toAddress() {
      return new LocationProfiles.Address(
          line1, Objects.requireNonNullElse(line2, ""), city, region, postalCode, countryCode);
    }
  }
}
