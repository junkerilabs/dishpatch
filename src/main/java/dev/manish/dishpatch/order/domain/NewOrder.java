package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.coupon.AppliedDiscounts;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.Seating;
import dev.manish.dishpatch.pricing.FeeBreakdown;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.pricing.PriceBreakdown;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Everything an order is written from, once the cart is validated and priced (KAN-193).
 *
 * @param locationId the location
 * @param orderNumber the number from the location's sequence (KAN-94)
 * @param customer the signed-in customer or the guest
 * @param fulfillment pickup, delivery or for here
 * @param deliveryAddress where a delivery order goes; empty for any other order
 * @param paymentMethod how the customer pays
 * @param taxRate the location's tax rate the order was priced with
 * @param breakdown the priced amounts, in the location's currency
 * @param fees the online ordering fee and the Dishpatch fee worked out on the breakdown's total,
 *     kept as the order's snapshot (KAN-230)
 * @param planId the location's plan when the order was placed; empty when it had none
 * @param lines the lines, in the order the customer added them
 * @param coupon the coupon used; empty for none
 * @param specialInstructions the customer's note for the whole order, saved as typed (BR-012);
 *     empty for none
 * @param autoAccept whether the location accepts the order without staff, as it was set when the
 *     order was placed (KAN-306)
 * @param placedAt when the order was placed, from the application clock
 * @param schedule the later time the customer asked for (KAN-298); empty for as soon as possible
 * @param source where the order came from (KAN-365)
 * @param label what staff call the order by, such as a table number or a name (KAN-366); empty for
 *     none
 * @param takenOffline how it arrived when a till took it without a connection; empty for every
 *     other order
 * @param seating where its guests sit and how many they are (KAN-485)
 * @param serviceCharge the service charge that the breakdown has (KAN-492)
 * @param automatic what came off by itself (KAN-519), as part of the breakdown's discount
 */
public record NewOrder(
    UUID locationId,
    String orderNumber,
    OrderCustomer customer,
    Fulfillment fulfillment,
    Optional<DeliveryAddress> deliveryAddress,
    PaymentMethod paymentMethod,
    BigDecimal taxRate,
    PriceBreakdown breakdown,
    FeeBreakdown fees,
    Optional<UUID> planId,
    List<NewOrderLine> lines,
    Optional<AppliedCoupon> coupon,
    String specialInstructions,
    boolean autoAccept,
    Instant placedAt,
    Optional<Schedule> schedule,
    OrderSource source,
    Optional<String> label,
    Optional<TakenOffline> takenOffline,
    Seating seating,
    AddedServiceCharge serviceCharge,
    AppliedDiscounts automatic) {

  /** The longest label a ticket still prints large. */
  public static final int MAX_LABEL = 40;

  /**
   * Checks the parts and copies the lines.
   *
   * @throws IllegalArgumentException if there are no lines, a delivery order has no address or a
   *     order of another kind has one, the fees were worked out on another total, or an order paid
   *     in cash has online fees, or the requested time is not after the order was placed, or an
   *     order that staff did not take says too little about who it is for, or an order from outside
   *     is paid here
   */
  public NewOrder {
    Objects.requireNonNull(locationId, "locationId");
    Objects.requireNonNull(orderNumber, "orderNumber");
    Objects.requireNonNull(customer, "customer");
    Objects.requireNonNull(fulfillment, "fulfillment");
    Objects.requireNonNull(deliveryAddress, "deliveryAddress");
    Objects.requireNonNull(paymentMethod, "paymentMethod");
    Objects.requireNonNull(taxRate, "taxRate");
    Objects.requireNonNull(breakdown, "breakdown");
    Objects.requireNonNull(fees, "fees");
    Objects.requireNonNull(planId, "planId");
    if (!fees.baseTotal().equals(breakdown.total())) {
      throw new IllegalArgumentException("The fees are worked out on the order's total");
    }
    if (paymentMethod != PaymentMethod.ONLINE
        && (fees.serviceFee().amount().signum() != 0
            || fees.dishpatchFee().amount().signum() != 0)) {
      throw new IllegalArgumentException("An order paid in cash has no online fees");
    }
    lines = List.copyOf(lines);
    Objects.requireNonNull(coupon, "coupon");
    Objects.requireNonNull(specialInstructions, "specialInstructions");
    Objects.requireNonNull(placedAt, "placedAt");
    Objects.requireNonNull(schedule, "schedule");
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(serviceCharge, "serviceCharge");
    Objects.requireNonNull(automatic, "automatic");
    label = label.map(String::strip).filter(text -> !text.isEmpty());
    if (label.filter(text -> text.length() > MAX_LABEL).isPresent()) {
      throw new IllegalArgumentException("A label has at most %d characters".formatted(MAX_LABEL));
    }
    boolean atTillOrExternal =
        source.channel() == OrderChannel.TILL || source.channel().isExternal();
    if (fulfillment == Fulfillment.FOR_HERE && !atTillOrExternal) {
      throw new IllegalArgumentException("Only staff take an order to eat in");
    }
    if (customer instanceof OrderCustomer.WalkIn && !atTillOrExternal) {
      throw new IllegalArgumentException("Only staff take an order without contact details");
    }
    if ((paymentMethod == PaymentMethod.ELSEWHERE) != source.channel().isExternal()) {
      throw new IllegalArgumentException("An order from outside is paid there, and no other is");
    }
    if (schedule.filter(later -> !later.requestedTime().isAfter(placedAt)).isPresent()) {
      throw new IllegalArgumentException("A requested time is after the order is placed");
    }
    if (takenOffline.isPresent() && source.device().isEmpty()) {
      throw new IllegalArgumentException("Only a paired till takes an order without a connection");
    }
    if (seating.table().isPresent() && fulfillment != Fulfillment.FOR_HERE) {
      throw new IllegalArgumentException("Only guests who eat in sit at a table");
    }
    if (lines.isEmpty()) {
      throw new IllegalArgumentException("An order needs at least one line");
    }
    if ((fulfillment == Fulfillment.DELIVERY) != deliveryAddress.isPresent()) {
      throw new IllegalArgumentException("A delivery order needs an address; no other has one");
    }
  }

  /**
   * An order taken with a connection, as almost all are.
   *
   * @param locationId as above
   * @param orderNumber as above
   * @param customer as above
   * @param fulfillment as above
   * @param deliveryAddress as above
   * @param paymentMethod as above
   * @param taxRate as above
   * @param breakdown as above
   * @param fees as above
   * @param planId as above
   * @param lines as above
   * @param coupon as above
   * @param specialInstructions as above
   * @param autoAccept as above
   * @param placedAt as above
   * @param schedule as above
   * @param source as above
   * @param label as above
   */
  public NewOrder(
      UUID locationId,
      String orderNumber,
      OrderCustomer customer,
      Fulfillment fulfillment,
      Optional<DeliveryAddress> deliveryAddress,
      PaymentMethod paymentMethod,
      BigDecimal taxRate,
      PriceBreakdown breakdown,
      FeeBreakdown fees,
      Optional<UUID> planId,
      List<NewOrderLine> lines,
      Optional<AppliedCoupon> coupon,
      String specialInstructions,
      boolean autoAccept,
      Instant placedAt,
      Optional<Schedule> schedule,
      OrderSource source,
      Optional<String> label) {
    this(
        locationId,
        orderNumber,
        customer,
        fulfillment,
        deliveryAddress,
        paymentMethod,
        taxRate,
        breakdown,
        fees,
        planId,
        lines,
        coupon,
        specialInstructions,
        autoAccept,
        placedAt,
        schedule,
        source,
        label,
        Optional.empty(),
        Seating.NONE,
        AddedServiceCharge.NONE,
        AppliedDiscounts.NONE);
  }

  /**
   * The coupon an order used.
   *
   * @param couponId the coupon
   * @param code the code the customer entered
   */
  public record AppliedCoupon(UUID couponId, String code) {

    /** Checks the parts. */
    public AppliedCoupon {
      Objects.requireNonNull(couponId, "couponId");
      Objects.requireNonNull(code, "code");
    }
  }

  /**
   * An order for a later time.
   *
   * @param requestedTime when the customer wants it
   * @param kitchenAt when the kitchen has to start it (KAN-301), which is when its ticket prints
   * @param cateringDate for a catering order (KAN-304), the date at the location it counts under;
   *     empty for an everyday order
   */
  public record Schedule(
      Instant requestedTime, Instant kitchenAt, Optional<LocalDate> cateringDate) {

    /**
     * Checks the parts.
     *
     * @throws IllegalArgumentException if the kitchen would start after the requested time
     */
    public Schedule {
      Objects.requireNonNull(requestedTime, "requestedTime");
      Objects.requireNonNull(kitchenAt, "kitchenAt");
      Objects.requireNonNull(cateringDate, "cateringDate");
      if (kitchenAt.isAfter(requestedTime)) {
        throw new IllegalArgumentException("The kitchen starts before the requested time");
      }
    }
  }
}
