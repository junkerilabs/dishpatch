package dev.manish.dishpatch.delivery.application;

import dev.manish.dishpatch.delivery.domain.Delivery;
import dev.manish.dishpatch.delivery.domain.DeliveryReport;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.order.DeliveryStatus;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.support.TestData;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.test.util.ReflectionTestUtils;

/** An order, its delivery and its location's DoorDash account, for the delivery tests. */
final class DeliveryFixtures {

  static final UUID LOCATION = UUID.randomUUID();
  static final UUID ORDER = UUID.randomUUID();
  static final Money GUEST_FEE = Money.of("4.00", "USD");
  static final OrderView.Guest GUEST =
      new OrderView.Guest(TestData.fullName(), TestData.email(), "+12125550142");
  static final String WEBHOOK_AUTHORIZATION = TestData.secret("Basic ", 40);
  static final IntegrationCredentials CREDENTIALS =
      new IntegrationCredentials(
          LOCATION,
          IntegrationProvider.DOORDASH,
          Map.of(),
          Map.of(IntegrationProvider.Fields.WEBHOOK_AUTHORIZATION_FIELD, WEBHOOK_AUTHORIZATION));

  private DeliveryFixtures() {}

  static OrderView order(OrderStatus status, OrderView.Payment payment) {
    return order(status, payment, true, Optional.empty());
  }

  static OrderView order(
      OrderStatus status, OrderView.Payment payment, boolean delivery, Optional<Instant> kitchen) {
    return order(status, payment, delivery, kitchen, Money.of("0.00", "USD"));
  }

  /** An order of 10.25: food for 5.00, a delivery fee of 4.00 and a tip of 1.25. */
  static OrderView order(
      OrderStatus status,
      OrderView.Payment payment,
      boolean delivery,
      Optional<Instant> kitchen,
      Money refunded) {
    Money zero = Money.of("0.00", "USD");
    return new OrderView(
        ORDER,
        LOCATION,
        "MS-1",
        status,
        Instant.parse("2026-12-26T17:00:00Z"),
        kitchen.map(at -> at.plusSeconds(1800)),
        kitchen,
        false,
        Optional.empty(),
        Optional.of(GUEST),
        delivery
            ? Optional.of(
                new OrderView.Address(
                    "5 Elm St", "", "New York", "NY", "10002", "US", "Ring twice"))
            : Optional.empty(),
        List.of(
            new OrderView.Line(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Cola",
                2,
                0,
                new BigDecimal("2.50"),
                new BigDecimal("5.00"),
                List.of(),
                "")),
        new OrderView.Totals(
            Money.of("5.00", "USD"),
            zero,
            zero,
            zero,
            zero,
            zero,
            GUEST_FEE,
            Money.of("1.25", "USD"),
            Money.of("10.25", "USD"),
            refunded),
        payment,
        "",
        OrderSource.WEBSITE,
        delivery ? Fulfillment.DELIVERY : Fulfillment.PICKUP,
        Optional.empty(),
        Optional.empty());
  }

  static Delivery delivery(DeliveryStatus status) {
    Delivery delivery = new Delivery(LOCATION, ORDER, GUEST_FEE);
    ReflectionTestUtils.setField(delivery, "id", UUID.randomUUID());
    ReflectionTestUtils.setField(delivery, "status", status);
    return delivery;
  }

  static DeliveryReport report(DeliveryStatus status) {
    return new DeliveryReport(
        Optional.of(status),
        Optional.of(975L),
        Optional.of(125L),
        Optional.of("https://track.example/1"),
        Optional.of("1343593362"),
        Optional.empty(),
        Optional.empty(),
        Optional.empty());
  }
}
