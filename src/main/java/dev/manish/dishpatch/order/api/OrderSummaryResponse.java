package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.application.OrderQueries.Summary;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.OrderChannel;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * One order in a list (KAN-97).
 *
 * @param id the order
 * @param locationId its location
 * @param orderNumber the number staff and the customer see
 * @param status where it stands
 * @param fulfillment pickup, delivery or for here
 * @param label what staff call the order by, such as a table number; absent for none
 * @param channel where it was placed: the website, a till, an app or a place outside
 * @param externalNumber its number where it was made; absent for an order made here (KAN-453)
 * @param payment where its payment stands
 * @param paymentMethod how the customer pays, so a paid cash order is told from one paid by card
 * @param customTenderName which of the location's own ways to pay it was paid with; absent for
 *     another way
 * @param total what the customer pays
 * @param currency the ISO 4217 code of the amounts
 * @param guestName the guest's name; absent for a signed-in customer
 * @param customerName the name of whoever ordered, signed in or guest; only in staff's answers, and
 *     absent once the customer deleted their account (KAN-341)
 * @param placedAt when it was placed
 * @param requestedTime the later time the customer asked for; absent for as soon as possible
 * @param kitchenAt when the kitchen starts an order for a later time; absent otherwise
 * @param catering whether it is a catering order
 * @param lines what was ordered, as on one order
 * @param specialInstructions the customer's note for the order; empty for none
 * @param offline how it arrived, when a till took it while it had no connection; only in staff's
 *     answers (KAN-382)
 * @param changedAt when staff last changed an order they took; only in staff's answers (KAN-462)
 * @param kitchenReceivedAt when the kitchen's program confirmed that the order is there; only in
 *     staff's answers (KAN-462)
 * @param table where the guests sit; only in staff's answers (KAN-485)
 * @param guests how many they are; only in staff's answers
 * @param takenBy the staff member who took it; only in staff's answers, and absent when the
 *     customer placed it themselves
 * @param balance what was paid and what is left, while tills hold something else than the total;
 *     only in staff's answers
 * @param visit since when its guests are at their table, who serves them and whether they have the
 *     bill; only in staff's answers, and absent without a table
 */
public record OrderSummaryResponse(
    UUID id,
    UUID locationId,
    String orderNumber,
    OrderStatus status,
    Fulfillment fulfillment,
    @Schema(description = "What staff call the order by, such as a table number or a name")
        String label,
    OrderChannel channel,
    @Schema(description = "Its number where it was made; absent for an order made here")
        String externalNumber,
    OrderView.Payment payment,
    PaymentMethod paymentMethod,
    @Schema(
            example = "House voucher",
            description =
                "With paymentMethod CUSTOM_TENDER, what the restaurant's own way to pay was called"
                    + " when the order was paid; absent otherwise")
        String customTenderName,
    BigDecimal total,
    String currency,
    String guestName,
    @Schema(
            description =
                "The name of whoever ordered, signed in or guest. Only in staff's answers; absent"
                    + " once the customer deleted their account")
        String customerName,
    Instant placedAt,
    Instant requestedTime,
    Instant kitchenAt,
    boolean catering,
    List<OrderResponse.OrderItem> lines,
    String specialInstructions,
    @Schema(
            description =
                "How it arrived, when a till took it while it had no connection. Only in staff's"
                    + " answers")
        OrderResponse.OrderOffline offline,
    @Schema(
            description =
                "When staff last changed an order they took; absent when they did not. Only in"
                    + " staff's answers")
        Instant changedAt,
    @Schema(
            description =
                "When the program that brings orders to the kitchen confirmed that this one is"
                    + " there; absent until then, and again after staff changed the order. Only in"
                    + " staff's answers")
        Instant kitchenReceivedAt,
    @Schema(description = "Where the guests sit. Only in staff's answers; absent without a table")
        OrderResponse.OrderTable table,
    @Schema(
            description =
                "How many guests there are. Only in staff's answers; absent when nobody said")
        Integer guests,
    @Schema(
            description =
                "The staff member who took it. Only in staff's answers; absent when the customer"
                    + " placed it themselves")
        UUID takenBy,
    @Schema(
            description =
                "While tills hold something else than the total: a part was paid, or staff changed"
                    + " the order after it was paid. Only in staff's answers; absent otherwise")
        OrderResponse.OrderBalance balance,
    @Schema(
            description =
                "How its guests are served. Only in staff's answers; absent without a table")
        OrderResponse.OrderVisit visit) {

  static OrderSummaryResponse of(Summary order) {
    return build(true, order, OrderResponse.OrderItem::of);
  }

  /** An order as its customer sees it in their list, without the kitchen's stations. */
  static OrderSummaryResponse withoutStaff(Summary order) {
    return build(false, order, OrderResponse.OrderItem::withoutStaff);
  }

  private static OrderSummaryResponse build(
      boolean staff, Summary order, Function<OrderView.Line, OrderResponse.OrderItem> line) {
    return new OrderSummaryResponse(
        order.id(),
        order.locationId(),
        order.orderNumber(),
        order.status(),
        order.fulfillment(),
        order.label().orElse(null),
        order.channel(),
        order.externalNumber().orElse(null),
        order.payment(),
        order.paymentMethod(),
        order.customTenderName().orElse(null),
        order.total().amount(),
        order.total().currency().getCurrencyCode(),
        order.guestName().orElse(null),
        order.customerName().orElse(null),
        order.placedAt(),
        order.requestedTime().orElse(null),
        order.kitchenAt().orElse(null),
        order.catering(),
        order.lines().stream().map(line).toList(),
        order.specialInstructions(),
        staff ? order.takenOffline().map(OrderResponse.OrderOffline::of).orElse(null) : null,
        staff ? order.lastChange().map(OrderView.LastChange::at).orElse(null) : null,
        staff ? order.kitchenReceivedAt().orElse(null) : null,
        staff ? order.seating().table().map(OrderResponse.OrderTable::of).orElse(null) : null,
        staff ? order.seating().guests().orElse(null) : null,
        staff ? order.takenBy().orElse(null) : null,
        staff ? order.balance().map(OrderResponse.OrderBalance::of).orElse(null) : null,
        staff ? order.visit().map(OrderResponse.OrderVisit::of).orElse(null) : null);
  }

  /** Leaves the customer's name and notes out of logs. */
  @Override
  public String toString() {
    return "OrderSummaryResponse[id=%s, orderNumber=%s, status=%s]"
        .formatted(id, orderNumber, status);
  }
}
