package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.api.LocationResponse.WindowResponse;
import dev.manish.dishpatch.location.api.LocationSummaryResponse.AddressResponse;
import dev.manish.dishpatch.location.application.AdminLocation;
import dev.manish.dishpatch.location.domain.LocationSettings;
import dev.manish.dishpatch.location.domain.OrderingRules;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A location as staff edit it. Amounts are decimal strings in the location's currency. The version
 * travels in the {@code ETag} header.
 *
 * @param id the location id
 * @param slug the URL name
 * @param name the name customers read
 * @param description a short text, left out when there is none
 * @param imageUrl the photo's {@code https} address, left out when there is none
 * @param address the street address
 * @param phone the phone number in E.164 form
 * @param email the contact email, left out when there is none
 * @param latitude degrees north, left out before geocoding
 * @param longitude degrees east, left out before geocoding
 * @param timeZone the IANA zone its hours are in
 * @param currency the ISO 4217 currency of its prices
 * @param orderPrefix the text order numbers start with
 * @param taxRate the tax rate as a fraction
 * @param restaurantFee the fee added to every order
 * @param deliveryFee the default delivery fee
 * @param minOrderAmount the smallest subtotal taken
 * @param pickupMinOrderAmount the smallest pickup subtotal, left out for the general one
 * @param deliveryMinOrderAmount the smallest delivery subtotal, left out for the general one
 * @param preparationMinutes how long an order usually takes
 * @param pickupPreparationMinutes pickup preparation time, left out for the general one
 * @param deliveryPreparationMinutes delivery preparation time, left out for the general one
 * @param lastOrderBufferMinutes how long before closing orders stop
 * @param acceptsPickup whether customers may collect orders
 * @param acceptsDelivery whether it delivers
 * @param acceptingOrders false while online ordering is paused
 * @param autoAcceptOrders whether new orders are accepted without staff, card orders once paid
 * @param cateringInquiries whether customers may send catering inquiries
 * @param staffDiscountLimit the percent of the food and drink staff may take off an order without a
 *     manager
 * @param takingOffNeedsManager whether staff need a manager to take a dish off an order once the
 *     kitchen has it
 * @param closedUntil the end of an early closure, left out when there is none
 * @param settings the storefront options
 * @param termsOfService the terms in plain text, left out when there are none
 * @param privacyPolicy the privacy policy, left out when there is none
 * @param weeklyHours the weekly windows
 */
@Schema(name = "AdminLocation")
public record AdminLocationResponse(
    UUID id,
    String slug,
    String name,
    String description,
    String imageUrl,
    AddressResponse address,
    String phone,
    String email,
    @Schema(type = "string") BigDecimal latitude,
    @Schema(type = "string") BigDecimal longitude,
    String timeZone,
    @Schema(example = "USD") String currency,
    String orderPrefix,
    @Schema(type = "string") BigDecimal taxRate,
    @Schema(type = "string") BigDecimal restaurantFee,
    @Schema(type = "string") BigDecimal deliveryFee,
    @Schema(type = "string") BigDecimal minOrderAmount,
    @Schema(type = "string") BigDecimal pickupMinOrderAmount,
    @Schema(type = "string") BigDecimal deliveryMinOrderAmount,
    int preparationMinutes,
    Integer pickupPreparationMinutes,
    Integer deliveryPreparationMinutes,
    int lastOrderBufferMinutes,
    boolean acceptsPickup,
    boolean acceptsDelivery,
    boolean acceptingOrders,
    boolean autoAcceptOrders,
    boolean cateringInquiries,
    @Schema(type = "string") BigDecimal staffDiscountLimit,
    boolean takingOffNeedsManager,
    Instant closedUntil,
    LocationSettings settings,
    String termsOfService,
    String privacyPolicy,
    List<WindowResponse> weeklyHours) {

  static AdminLocationResponse of(AdminLocation location) {
    OrderingRules rules = location.rules();
    return new AdminLocationResponse(
        location.id(),
        location.slug(),
        location.name(),
        location.description(),
        location.imageUrl(),
        AddressResponse.of(location.address()),
        location.phone(),
        location.email(),
        location.latitude(),
        location.longitude(),
        location.timeZone().getId(),
        location.currency().getCurrencyCode(),
        location.orderPrefix(),
        rules.taxRate(),
        rules.restaurantFee(),
        rules.deliveryFee(),
        rules.minOrderAmount(),
        rules.pickupMinOrderAmount(),
        rules.deliveryMinOrderAmount(),
        rules.preparationMinutes(),
        rules.pickupPreparationMinutes(),
        rules.deliveryPreparationMinutes(),
        rules.lastOrderBufferMinutes(),
        rules.acceptsPickup(),
        rules.acceptsDelivery(),
        location.acceptingOrders(),
        location.autoAcceptOrders(),
        location.cateringInquiries(),
        location.staffDiscountLimit(),
        location.takingOffNeedsManager(),
        location.closedUntil(),
        location.settings(),
        location.termsOfService(),
        location.privacyPolicy(),
        location.weeklyHours().stream().map(WindowResponse::of).toList());
  }
}
