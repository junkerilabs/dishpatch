package dev.manish.dishpatch.order;

import dev.manish.dishpatch.order.domain.DeliveryAddress;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.NewOrderLine;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.pricing.DishpatchFee;
import dev.manish.dishpatch.pricing.FeeBreakdown;
import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.LocationCharges;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.pricing.OrderPricing;
import dev.manish.dishpatch.pricing.PriceBreakdown;
import dev.manish.dishpatch.pricing.PriceLine;
import dev.manish.dishpatch.pricing.PricedOrder;
import dev.manish.dishpatch.pricing.PricingRequest;
import dev.manish.dishpatch.pricing.ProcessingFee;
import dev.manish.dishpatch.pricing.ServiceFees;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.support.TestData;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Orders priced by the real calculator, for the order tests. */
public final class OrderFixtures {

  /** The guest's email as the order keeps it: the fixture passes it upper-cased. */
  public static final String GUEST_EMAIL = TestData.email();

  /** When the fixture orders are placed. */
  public static final Instant PLACED_AT = Instant.parse("2026-12-19T17:00:00Z");

  /** The processing rate and fixed fee fixtures use, as Stripe's standard US pricing. */
  public static final ProcessingFee PROCESSING =
      new ProcessingFee(new BigDecimal("0.029"), Money.of("0.30", "USD"));

  /** Not instantiated; the methods are static. */
  private OrderFixtures() {}

  /**
   * Fees for an order that owes none: no online ordering fee and no Dishpatch fee, so its total is
   * the breakdown's total. Cash orders say so; card orders read as waived by a plan.
   *
   * @param breakdown the order's priced amounts
   * @param method how the customer pays
   * @return the fees
   */
  public static FeeBreakdown noFees(PriceBreakdown breakdown, PaymentMethod method) {
    Money total = breakdown.total();
    DishpatchFee.NoFee reason =
        method == PaymentMethod.ONLINE ? DishpatchFee.NoFee.WAIVED : DishpatchFee.NoFee.CASH;
    return ServiceFees.calculate(
        FeePayer.RESTAURANT,
        DishpatchFee.none(reason, Money.zero(total.currency())),
        PROCESSING,
        total);
  }

  /**
   * The same order with the fees a fee payer and Dishpatch fee give it, worked out as checkout does
   * (KAN-218, KAN-230).
   *
   * @param order the order
   * @param payer who pays the fees
   * @param dishpatchFee the Dishpatch fee the location's policy answers
   * @param planId the location's plan, or empty
   * @return the order with its fees
   */
  public static NewOrder withFees(
      NewOrder order, FeePayer payer, DishpatchFee dishpatchFee, Optional<UUID> planId) {
    return new NewOrder(
        order.locationId(),
        order.orderNumber(),
        order.customer(),
        order.fulfillment(),
        order.deliveryAddress(),
        order.paymentMethod(),
        order.taxRate(),
        order.breakdown(),
        ServiceFees.calculate(payer, dishpatchFee, PROCESSING, order.breakdown().total()),
        planId,
        order.lines(),
        order.coupon(),
        order.specialInstructions(),
        order.autoAccept(),
        order.placedAt(),
        order.schedule(),
        order.source(),
        order.label());
  }

  /**
   * The same order from a location that accepts orders automatically (KAN-306); the other fixtures
   * wait for staff.
   *
   * @param order the order
   * @return the order, accepted without staff once nothing holds it back
   */
  public static NewOrder autoAccepted(NewOrder order) {
    return new NewOrder(
        order.locationId(),
        order.orderNumber(),
        order.customer(),
        order.fulfillment(),
        order.deliveryAddress(),
        order.paymentMethod(),
        order.taxRate(),
        order.breakdown(),
        order.fees(),
        order.planId(),
        order.lines(),
        order.coupon(),
        order.specialInstructions(),
        true,
        order.placedAt(),
        order.schedule(),
        order.source(),
        order.label());
  }

  /**
   * The same order for a later time (KAN-298).
   *
   * @param order the order
   * @param requestedTime when the customer wants it
   * @param kitchenAt when the kitchen starts it
   * @return the scheduled order
   */
  public static NewOrder scheduled(NewOrder order, Instant requestedTime, Instant kitchenAt) {
    return new NewOrder(
        order.locationId(),
        order.orderNumber(),
        order.customer(),
        order.fulfillment(),
        order.deliveryAddress(),
        order.paymentMethod(),
        order.taxRate(),
        order.breakdown(),
        order.fees(),
        order.planId(),
        order.lines(),
        order.coupon(),
        order.specialInstructions(),
        order.autoAccept(),
        order.placedAt(),
        Optional.of(new NewOrder.Schedule(requestedTime, kitchenAt, Optional.empty())),
        OrderSource.WEBSITE,
        Optional.empty());
  }

  /**
   * The same order from somewhere else, such as a till (KAN-365); the other fixtures come from the
   * website.
   *
   * @param order the order
   * @param source where it came from
   * @return the order from there
   */
  public static NewOrder from(NewOrder order, OrderSource source) {
    return from(order, order.customer(), source);
  }

  /**
   * The same order for someone else and from somewhere else, such as a walk-in's from a till.
   *
   * @param order the order
   * @param customer who it is for
   * @param source where it came from
   * @return the order from there
   */
  public static NewOrder from(NewOrder order, OrderCustomer customer, OrderSource source) {
    return new NewOrder(
        order.locationId(),
        order.orderNumber(),
        customer,
        order.fulfillment(),
        order.deliveryAddress(),
        order.paymentMethod(),
        order.taxRate(),
        order.breakdown(),
        order.fees(),
        order.planId(),
        order.lines(),
        order.coupon(),
        order.specialInstructions(),
        order.autoAccept(),
        order.placedAt(),
        order.schedule(),
        source,
        order.label());
  }

  /**
   * The same delivery to another address.
   *
   * @param order a delivery order
   * @param address where it goes
   * @return the order to there
   */
  public static NewOrder deliveredTo(NewOrder order, DeliveryAddress address) {
    return new NewOrder(
        order.locationId(),
        order.orderNumber(),
        order.customer(),
        order.fulfillment(),
        Optional.of(address),
        order.paymentMethod(),
        order.taxRate(),
        order.breakdown(),
        order.fees(),
        order.planId(),
        order.lines(),
        order.coupon(),
        order.specialInstructions(),
        order.autoAccept(),
        order.placedAt(),
        order.schedule(),
        order.source(),
        order.label());
  }

  /**
   * The same order to eat in, taken at a till and paid in cash (KAN-366).
   *
   * @param order a pickup order
   * @param label what staff call it by
   * @return the order to eat in
   */
  public static NewOrder forHere(NewOrder order, String label) {
    return new NewOrder(
        order.locationId(),
        order.orderNumber(),
        order.customer(),
        Fulfillment.FOR_HERE,
        order.deliveryAddress(),
        PaymentMethod.CASH_ON_PICKUP,
        order.taxRate(),
        order.breakdown(),
        noFees(order.breakdown(), PaymentMethod.CASH_ON_PICKUP),
        order.planId(),
        order.lines(),
        order.coupon(),
        order.specialInstructions(),
        order.autoAccept(),
        order.placedAt(),
        order.schedule(),
        new OrderSource(OrderChannel.TILL, Optional.empty(), Optional.empty()),
        Optional.of(label));
  }

  /**
   * A guest pickup order of two burgers (one with cheese) and a cola, at 8 percent tax with a 2.00
   * coupon and a 3.00 tip.
   *
   * @param locationId the location
   * @param burgerId the burger menu item
   * @param colaId the cola menu item
   * @param cheeseId the cheese modifier choice
   * @param orderNumber the order number
   * @return the order to write
   */
  public static NewOrder guestPickup(
      UUID locationId, UUID burgerId, UUID colaId, UUID cheeseId, String orderNumber) {
    return guestPickup(locationId, burgerId, colaId, cheeseId, orderNumber, UUID.randomUUID());
  }

  /**
   * The same guest pickup order with a coupon the database has, for tests that save it.
   *
   * @param locationId the location
   * @param burgerId the burger menu item
   * @param colaId the cola menu item
   * @param cheeseId the cheese modifier choice
   * @param orderNumber the order number
   * @param couponId the coupon, such as one from {@link #saveCoupon}
   * @return the order to write
   */
  public static NewOrder guestPickup(
      UUID locationId,
      UUID burgerId,
      UUID colaId,
      UUID cheeseId,
      String orderNumber,
      UUID couponId) {
    PricedOrder priced =
        new OrderPricing()
            .price(
                new PricingRequest(
                    List.of(
                        new PriceLine(usd("9.50"), List.of(usd("1.00")), 2),
                        new PriceLine(usd("2.50"), List.of(), 1)),
                    Fulfillment.PICKUP,
                    new LocationCharges(new BigDecimal("0.08"), usd("1.00"), true, usd("4.00")),
                    usd("2.00"),
                    usd("3.00")));
    return new NewOrder(
        locationId,
        orderNumber,
        new OrderCustomer.Guest(" Ana ", GUEST_EMAIL.toUpperCase(Locale.ROOT), "+12125550123"),
        Fulfillment.PICKUP,
        Optional.empty(),
        PaymentMethod.ONLINE,
        new BigDecimal("0.08"),
        priced.breakdown(),
        OrderFixtures.noFees(priced.breakdown(), PaymentMethod.ONLINE),
        Optional.empty(),
        List.of(
            new NewOrderLine(
                burgerId,
                "Burger",
                new BigDecimal("9.50"),
                List.of(
                    new NewOrderLine.Modifier(
                        cheeseId, "Extras", "Cheese", new BigDecimal("1.00"))),
                "<no onions>",
                priced.lines().get(0)),
            new NewOrderLine(
                colaId, "Cola", new BigDecimal("2.50"), List.of(), "", priced.lines().get(1))),
        Optional.of(new NewOrder.AppliedCoupon(couponId, "SAVE2")),
        "Ring the bell",
        false,
        PLACED_AT,
        Optional.empty(),
        OrderSource.WEBSITE,
        Optional.empty());
  }

  /**
   * A signed-in customer's delivery order of one cola, with no tax, coupon or tip.
   *
   * @param locationId the location
   * @param customerId the customer
   * @param colaId the cola menu item
   * @param orderNumber the order number
   * @return the order to write
   */
  public static NewOrder customerDelivery(
      UUID locationId, UUID customerId, UUID colaId, String orderNumber) {
    PricedOrder priced =
        new OrderPricing()
            .price(
                new PricingRequest(
                    List.of(new PriceLine(usd("2.50"), List.of(), 1)),
                    Fulfillment.DELIVERY,
                    new LocationCharges(BigDecimal.ZERO, usd("0"), true, usd("4.00")),
                    usd("0"),
                    usd("0")));
    return new NewOrder(
        locationId,
        orderNumber,
        new OrderCustomer.SignedIn(customerId),
        Fulfillment.DELIVERY,
        Optional.of(new DeliveryAddress("5 Elm St", null, "New York", "NY", "10002", "us", null)),
        PaymentMethod.CASH_ON_DELIVERY,
        BigDecimal.ZERO,
        priced.breakdown(),
        OrderFixtures.noFees(priced.breakdown(), PaymentMethod.CASH_ON_DELIVERY),
        Optional.empty(),
        List.of(
            new NewOrderLine(
                colaId, "Cola", new BigDecimal("2.50"), List.of(), "", priced.lines().get(0))),
        Optional.empty(),
        "",
        false,
        PLACED_AT,
        Optional.empty(),
        OrderSource.WEBSITE,
        Optional.empty());
  }

  /**
   * The same order paid by card instead of in cash, with no fees.
   *
   * @param order the order
   * @return the order, waiting for its payment
   */
  public static NewOrder paidOnline(NewOrder order) {
    return new NewOrder(
        order.locationId(),
        order.orderNumber(),
        order.customer(),
        order.fulfillment(),
        order.deliveryAddress(),
        PaymentMethod.ONLINE,
        order.taxRate(),
        order.breakdown(),
        noFees(order.breakdown(), PaymentMethod.ONLINE),
        order.planId(),
        order.lines(),
        order.coupon(),
        order.specialInstructions(),
        order.autoAccept(),
        order.placedAt(),
        order.schedule(),
        order.source(),
        order.label());
  }

  /**
   * A signed-in customer's pickup order of one cola, paid by card, with no tax, coupon or tip, so
   * its total is 2.50.
   *
   * @param locationId the location
   * @param customerId the customer
   * @param colaId the cola menu item
   * @param orderNumber the order number
   * @return the order to write
   */
  public static NewOrder customerPickupPaidOnline(
      UUID locationId, UUID customerId, UUID colaId, String orderNumber) {
    return customerPickupPaidOnline(locationId, customerId, colaId, orderNumber, usd("2.50"), 1);
  }

  /**
   * A signed-in customer's pickup order of colas at a price, paid by card, with no tax or fees.
   *
   * @param locationId the location
   * @param customerId the customer
   * @param colaId the cola menu item
   * @param orderNumber the order number
   * @param unitPrice the price of one cola
   * @param quantity how many colas
   * @return the order to write
   */
  public static NewOrder customerPickupPaidOnline(
      UUID locationId,
      UUID customerId,
      UUID colaId,
      String orderNumber,
      Money unitPrice,
      int quantity) {
    PricedOrder priced =
        new OrderPricing()
            .price(
                new PricingRequest(
                    List.of(new PriceLine(unitPrice, List.of(), quantity)),
                    Fulfillment.PICKUP,
                    new LocationCharges(BigDecimal.ZERO, usd("0"), true, usd("4.00")),
                    usd("0"),
                    usd("0")));
    return new NewOrder(
        locationId,
        orderNumber,
        new OrderCustomer.SignedIn(customerId),
        Fulfillment.PICKUP,
        Optional.empty(),
        PaymentMethod.ONLINE,
        BigDecimal.ZERO,
        priced.breakdown(),
        OrderFixtures.noFees(priced.breakdown(), PaymentMethod.ONLINE),
        Optional.empty(),
        List.of(
            new NewOrderLine(
                colaId, "Cola", unitPrice.amount(), List.of(), "", priced.lines().get(0))),
        Optional.empty(),
        "",
        false,
        PLACED_AT,
        Optional.empty(),
        OrderSource.WEBSITE,
        Optional.empty());
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }

  /**
   * Writes the 2.00 coupon the guest pickup order uses, so an order that names it can be saved.
   *
   * @param jdbc runs the insert
   * @param tenantId the tenant
   * @return the coupon's id
   */
  public static UUID saveCoupon(JdbcClient jdbc, UUID tenantId) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            insert into coupons (id, tenant_id, code, type, amount_off, valid_from)
            values (:id, :tenantId, 'SAVE2', 'FIXED_AMOUNT', 2.00, :from)
            """)
        .param("id", id)
        .param("tenantId", tenantId)
        .param("from", Timestamp.from(PLACED_AT))
        .update();
    return id;
  }

  /**
   * Writes a platform plan, so an order can keep the plan its location had (KAN-230).
   *
   * @param jdbc runs the insert
   * @return the plan's id
   */
  public static UUID savePlan(JdbcClient jdbc) {
    UUID id = UUID.randomUUID();
    jdbc.sql("insert into plans (id, code, name) values (:id, :code, 'Monthly')")
        .param("id", id)
        .param("code", "plan-%s".formatted(TestData.hex(8)))
        .update();
    return id;
  }

  /**
   * The tenant's 2.00 coupon from {@link #saveCoupon}, written the first time it is asked for, so
   * tests that place several orders in one tenant share it.
   *
   * @param jdbc runs the query and the insert
   * @param tenantId the tenant
   * @return the coupon's id
   */
  public static UUID coupon(JdbcClient jdbc, UUID tenantId) {
    return jdbc.sql("select id from coupons where tenant_id = :tenantId and code = 'SAVE2'")
        .param("tenantId", tenantId)
        .query(UUID.class)
        .optional()
        .orElseGet(() -> saveCoupon(jdbc, tenantId));
  }
}
