package dev.manish.dishpatch.order.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.ScenarioColumns;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.aggregator.ArgumentsAccessor;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.springframework.test.util.ReflectionTestUtils;

/** The golden order-state scenarios, run through the order itself. */
class OrderStatusScenarioTest {

  private static final String STAFF = "/scenarios/order-states/staff-transitions.csv";
  private static final String FOR_HERE = "/scenarios/order-states/for-here-transitions.csv";
  private static final String CUSTOMER = "/scenarios/order-states/customer-cancel.csv";
  private static final String UNPAID = "/scenarios/order-states/unpaid-online-orders.csv";
  private static final String UNPAID_CORRECTED =
      "/scenarios/order-states/unpaid-online-orders-corrected.csv";

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = STAFF, numLinesToSkip = 1)
  void staffTransitions(ArgumentsAccessor row) {
    assertTransition(ScenarioColumns.of(STAFF), row);
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = FOR_HERE, numLinesToSkip = 1)
  void forHereTransitions(ArgumentsAccessor row) {
    assertTransition(ScenarioColumns.of(FOR_HERE), row);
  }

  private static void assertTransition(ScenarioColumns columns, ArgumentsAccessor row) {
    Order order = paidOrder(fulfillment(columns.get(row, "fulfillment")));
    OrderStatus from = status(columns.get(row, "from_status"));
    OrderStatus to = status(columns.get(row, "to_status"));
    ReflectionTestUtils.setField(order, "status", from);

    assertThat(OrderTransitions.allowed(order.getFulfillment(), from, to))
        .isEqualTo(allowed(columns.get(row, "outcome")));
    if (allowed(columns.get(row, "outcome"))) {
      assertThat(order.moveTo(to)).isEqualTo(from);
      assertThat(order.getStatus()).isEqualTo(to);
    } else {
      assertRefused(() -> order.moveTo(to), OrderErrorCode.ORDER_STATUS_NOT_ALLOWED);
      assertThat(order.getStatus()).isEqualTo(from);
    }
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = CUSTOMER, numLinesToSkip = 1)
  void customerCancel(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(CUSTOMER);
    Order order = paidOrder(fulfillment(columns.get(row, "fulfillment")));
    OrderStatus status = status(columns.get(row, "status"));
    ReflectionTestUtils.setField(order, "status", status);

    if (allowed(columns.get(row, "outcome"))) {
      assertThat(order.cancelForCustomer()).isEqualTo(status);
      assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
    } else {
      assertRefused(order::cancelForCustomer, OrderErrorCode.ORDER_CANCEL_TOO_LATE);
    }
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = UNPAID, numLinesToSkip = 1)
  void unpaidOnlineOrders(ArgumentsAccessor row) {
    assertUnpaid(ScenarioColumns.of(UNPAID), row);
  }

  @Tag("corrected-expectation")
  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = UNPAID_CORRECTED, numLinesToSkip = 1)
  void unpaidOnlineOrdersCorrectedByDecisionLog(ArgumentsAccessor row) {
    assertUnpaid(ScenarioColumns.of(UNPAID_CORRECTED), row);
  }

  private static void assertUnpaid(ScenarioColumns columns, ArgumentsAccessor row) {
    Order order = onlineOrder(fulfillment(columns.get(row, "fulfillment")));
    ReflectionTestUtils.setField(
        order, "paymentStatus", PaymentStatus.valueOf(upper(columns.get(row, "payment_status"))));
    ReflectionTestUtils.setField(order, "status", status(columns.get(row, "from_status")));
    OrderStatus to = status(columns.get(row, "to_status"));

    if (allowed(columns.get(row, "outcome"))) {
      order.moveTo(to);
      assertThat(order.getStatus()).isEqualTo(to);
    } else {
      assertRefused(() -> order.moveTo(to), OrderErrorCode.ORDER_NOT_PAID);
    }
  }

  /** An online order in the given fulfillment whose payment arrived. */
  static Order paidOrder(Fulfillment fulfillment) {
    Order order = onlineOrder(fulfillment);
    order.recordPaymentReceived();
    return order;
  }

  /** An online order in the given fulfillment, still waiting for its payment. */
  static Order onlineOrder(Fulfillment fulfillment) {
    UUID location = UUID.randomUUID();
    NewOrder pickup =
        OrderFixtures.guestPickup(
            location, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1");
    NewOrder placed =
        switch (fulfillment) {
          case PICKUP -> pickup;
          case DELIVERY ->
              OrderFixtures.customerDelivery(
                  location, UUID.randomUUID(), UUID.randomUUID(), "MS-1");
          case FOR_HERE -> OrderFixtures.forHere(pickup, "Table 12");
        };
    return Order.place(
        new NewOrder(
            placed.locationId(),
            placed.orderNumber(),
            placed.customer(),
            placed.fulfillment(),
            placed.deliveryAddress(),
            PaymentMethod.ONLINE,
            placed.taxRate(),
            placed.breakdown(),
            OrderFixtures.noFees(placed.breakdown(), PaymentMethod.ONLINE),
            Optional.empty(),
            placed.lines(),
            placed.coupon(),
            placed.specialInstructions(),
            placed.autoAccept(),
            placed.placedAt(),
            placed.schedule(),
            placed.source(),
            placed.label()));
  }

  private static void assertRefused(Runnable attempt, OrderErrorCode code) {
    assertThatThrownBy(attempt::run)
        .isInstanceOfSatisfying(
            DomainException.class, error -> assertThat(error.code()).isEqualTo(code));
  }

  private static boolean allowed(String outcome) {
    return "ALLOWED".equals(outcome);
  }

  private static Fulfillment fulfillment(String value) {
    return Fulfillment.valueOf(upper(value));
  }

  private static OrderStatus status(String value) {
    return OrderStatus.valueOf(upper(value));
  }

  private static String upper(String value) {
    return value.toUpperCase(Locale.ROOT);
  }
}
