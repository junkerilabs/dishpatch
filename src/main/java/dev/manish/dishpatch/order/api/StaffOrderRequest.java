package dev.manish.dishpatch.order.api;

import static dev.manish.dishpatch.shared.validation.PlainText.LINES;
import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.order.api.PlaceOrderRequest.OrderLineRequest;
import dev.manish.dishpatch.order.application.Checkout.PlaceOrder;
import dev.manish.dishpatch.order.application.Checkout.StaffOrder;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.pricing.Fulfillment;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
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
 * An order that staff take for a guest.
 *
 * @param fulfillment {@code FOR_HERE} or {@code PICKUP}, which is also an order to go
 * @param lines what to order
 * @param label what staff call the order by, such as a table number; none when left out
 * @param specialInstructions a note for the whole order, saved as typed
 * @param guest what the guest said about themselves; nothing when left out
 * @param requestedTime when the guest picks it up; left out for as soon as possible
 */
@Schema(name = "StaffOrderRequest")
record StaffOrderRequest(
    @NotNull Fulfillment fulfillment,
    @NotNull @Size(min = 1, max = Cart.MAX_LINES) List<@NotNull @Valid OrderLineRequest> lines,
    @Schema(description = "What staff call the order by, such as a table number or a name")
        @Size(max = NewOrder.MAX_LABEL) @Pattern(regexp = ONE_LINE) String label,
    @Size(max = Cart.MAX_INSTRUCTIONS) @Pattern(regexp = LINES) String specialInstructions,
    @Valid WalkInDetails guest,
    Instant requestedTime) {

  /** Staff take everyday orders, which hold at most {@value Cart#MAX_QUANTITY} units on a line. */
  @JsonIgnore
  @AssertTrue(
      message =
          "an order that staff take holds at most 50 units on each of its lines; add a line for"
              + " more")
  public boolean isQuantityAllowed() {
    return lines == null
        || lines.stream().allMatch(line -> line == null || line.quantity() <= Cart.MAX_QUANTITY);
  }

  /** The till sends nobody out with an order, and someone who eats in is there now. */
  @JsonIgnore
  @AssertTrue(
      message = "staff take orders to eat in now, or for pickup now or later, and no deliveries")
  public boolean isFulfillmentAllowed() {
    return fulfillment == null
        || fulfillment == Fulfillment.PICKUP
        || (fulfillment == Fulfillment.FOR_HERE && requestedTime == null);
  }

  StaffOrder toStaffOrder(UUID locationId) {
    return new StaffOrder(
        new PlaceOrder(
            new Cart(
                locationId,
                fulfillment,
                null,
                lines.stream().map(OrderLineRequest::toLine).toList(),
                requestedTime,
                false),
            // Paid at the counter. How it was paid is recorded with the payment.
            PaymentMethod.CASH_ON_PICKUP,
            BigDecimal.ZERO,
            Optional.empty(),
            Objects.requireNonNullElse(specialInstructions, ""),
            null,
            null,
            0),
        guest == null ? WalkInDetails.NOTHING.toWalkIn() : guest.toWalkIn(),
        Optional.ofNullable(label).filter(text -> !text.isBlank()));
  }

  /**
   * What a guest said about themselves, all of it optional.
   *
   * @param name the name to call out
   * @param phone their phone number in E.164 form
   * @param email where to send the receipt
   */
  @Schema(name = "WalkInDetailsRequest")
  record WalkInDetails(
      @Size(max = 100) @Pattern(regexp = ONE_LINE) String name,
      @Pattern(regexp = "\\+[1-9][0-9]{6,14}") String phone,
      @Email @Size(max = 254) String email) {

    private static final WalkInDetails NOTHING = new WalkInDetails(null, null, null);

    OrderCustomer.WalkIn toWalkIn() {
      return new OrderCustomer.WalkIn(
          Optional.ofNullable(name),
          Optional.ofNullable(email).filter(text -> !text.isBlank()),
          Optional.ofNullable(phone));
    }

    /** Leaves the contact details out of logs. */
    @Override
    public String toString() {
      return "WalkInDetails[]";
    }
  }
}
