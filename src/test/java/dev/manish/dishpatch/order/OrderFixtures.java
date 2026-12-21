package dev.manish.dishpatch.order;

import dev.manish.dishpatch.order.domain.DeliveryAddress;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.NewOrderLine;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.LocationCharges;
import dev.manish.dishpatch.pricing.OrderPricing;
import dev.manish.dishpatch.pricing.PriceLine;
import dev.manish.dishpatch.pricing.PricedOrder;
import dev.manish.dishpatch.pricing.PricingRequest;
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

  /** Not instantiated; the methods are static. */
  private OrderFixtures() {}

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
        PLACED_AT);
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
        List.of(
            new NewOrderLine(
                colaId, "Cola", new BigDecimal("2.50"), List.of(), "", priced.lines().get(0))),
        Optional.empty(),
        "",
        PLACED_AT);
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
    PricedOrder priced =
        new OrderPricing()
            .price(
                new PricingRequest(
                    List.of(new PriceLine(usd("2.50"), List.of(), 1)),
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
        List.of(
            new NewOrderLine(
                colaId, "Cola", new BigDecimal("2.50"), List.of(), "", priced.lines().get(0))),
        Optional.empty(),
        "",
        PLACED_AT);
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
