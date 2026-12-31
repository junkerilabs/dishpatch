package dev.manish.dishpatch.order.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class OrderStatusMovesTest {

  @Test
  void paymentReceived_isRecordedOnceAndUnlocksTheKitchen() {
    Order order = OrderStatusScenarioTest.onlineOrder(Fulfillment.PICKUP);

    assertThat(order.recordPaymentReceived()).isTrue();
    assertThat(order.recordPaymentReceived()).isFalse();
    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
    assertThat(order.moveTo(OrderStatus.CONFIRMED)).isEqualTo(OrderStatus.PENDING);
  }

  @Test
  void failedPayment_canStillArrive() {
    Order order = OrderStatusScenarioTest.onlineOrder(Fulfillment.DELIVERY);
    ReflectionTestUtils.setField(order, "paymentStatus", PaymentStatus.FAILED);

    assertThat(order.recordPaymentReceived()).isTrue();
  }

  @Test
  void refundedOrder_takesNoNewPayment() {
    Order order = OrderStatusScenarioTest.paidOrder(Fulfillment.PICKUP);
    ReflectionTestUtils.setField(order, "paymentStatus", PaymentStatus.REFUNDED);

    assertAlreadyRefunded(order);
    ReflectionTestUtils.setField(order, "paymentStatus", PaymentStatus.PARTIALLY_REFUNDED);
    assertAlreadyRefunded(order);
  }

  @Test
  void cashOrder_movesWithoutWaitingForPayment() {
    Order order =
        Order.place(
            OrderFixtures.customerDelivery(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1"));

    assertThat(order.getPaymentMethod()).isEqualTo(PaymentMethod.CASH_ON_DELIVERY);
    assertThat(order.moveTo(OrderStatus.CONFIRMED)).isEqualTo(OrderStatus.PENDING);
  }

  @Test
  void cashOnDelivery_isPaidOnceDelivered() {
    Order order =
        Order.place(
            OrderFixtures.customerDelivery(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1"));

    order.moveTo(OrderStatus.CONFIRMED);
    order.moveTo(OrderStatus.OUT_FOR_DELIVERY);
    assertThat(order.isPaidAtHandover()).isFalse();
    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PENDING);

    order.moveTo(OrderStatus.DELIVERED);
    assertThat(order.isPaidAtHandover()).isTrue();
    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
    assertThat(order.holdsCardPayment()).isFalse();
  }

  @Test
  void cashOnPickup_isPaidOncePickedUp_andNotWhenCancelled() {
    Order pickedUp = OrderStatusPropertiesTest.cashPickup();
    pickedUp.moveTo(OrderStatus.PICKED_UP);
    assertThat(pickedUp.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);

    Order cancelled = OrderStatusPropertiesTest.cashPickup();
    cancelled.moveTo(OrderStatus.CANCELLED);
    assertThat(cancelled.isPaidAtHandover()).isFalse();
    assertThat(cancelled.getPaymentStatus()).isEqualTo(PaymentStatus.PENDING);
  }

  @Test
  void cashTakenAtTill_becomesHowTheOrderWasPaid_andStaysSoAtTheHandover() {
    Order order = OrderStatusPropertiesTest.cashPickup();
    assertThat(order.isPayableAtTill()).isTrue();

    order.payAtTill(PaymentMethod.CASH_AT_TILL);

    assertThat(order.getPaymentMethod()).isEqualTo(PaymentMethod.CASH_AT_TILL);
    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
    assertThat(order.holdsTillPayment()).isTrue();
    assertThat(order.holdsCardPayment()).isFalse();
    assertThatIllegalStateException().isThrownBy(() -> order.payAtTill(PaymentMethod.CASH_AT_TILL));
    order.moveTo(OrderStatus.PICKED_UP);
    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
  }

  @Test
  void cashTakenAtTill_goesBackBeforeTheOrderIsCancelled() {
    Order order = OrderStatusPropertiesTest.cashPickup();
    order.payAtTill(PaymentMethod.CASH_AT_TILL);

    assertThatThrownBy(() -> order.moveTo(OrderStatus.CANCELLED))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(OrderErrorCode.ORDER_CASH_NOT_RETURNED));
    assertThat(order.recordRefund(order.getTotal(), Map.of())).isTrue();
    order.moveTo(OrderStatus.CANCELLED);
    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.REFUNDED);
  }

  /** What went back before the handover stays gone back. */
  @Test
  void partlyRefundedCash_isHandedOverWithoutAnotherPayment() {
    Order order = OrderStatusPropertiesTest.cashPickup();
    order.payAtTill(PaymentMethod.CASH_AT_TILL);
    order.recordRefund(Money.of("0.50", "USD"), Map.of());

    order.moveTo(OrderStatus.PICKED_UP);

    assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);
  }

  @Test
  void onlineAndCancelledOrders_takeNoCashAtTill() {
    assertThat(OrderStatusScenarioTest.onlineOrder(Fulfillment.PICKUP).isPayableAtTill()).isFalse();
    Order cancelled = OrderStatusPropertiesTest.cashPickup();
    cancelled.moveTo(OrderStatus.CANCELLED);
    assertThat(cancelled.isPayableAtTill()).isFalse();
  }

  @Test
  void refusal_namesBothStatusesInWords() {
    Order order = OrderStatusScenarioTest.paidOrder(Fulfillment.DELIVERY);
    ReflectionTestUtils.setField(order, "status", OrderStatus.OUT_FOR_DELIVERY);

    assertThatThrownBy(() -> order.moveTo(OrderStatus.READY))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> {
              assertThat(error.code()).isEqualTo(OrderErrorCode.ORDER_STATUS_NOT_ALLOWED);
              assertThat(error.getBody().getDetail())
                  .isEqualTo("An order that is out for delivery cannot become ready");
            });
    assertThatNullPointerException().isThrownBy(() -> order.moveTo(null));
  }

  @Test
  void finalStatuses_haveNoNextStep() {
    for (OrderStatus done :
        new OrderStatus[] {OrderStatus.DELIVERED, OrderStatus.PICKED_UP, OrderStatus.CANCELLED}) {
      assertThat(OrderTransitions.next(Fulfillment.DELIVERY, done)).isEmpty();
      assertThat(OrderTransitions.next(Fulfillment.PICKUP, done)).isEmpty();
    }
    assertThat(OrderTransitions.next(Fulfillment.PICKUP, OrderStatus.PENDING))
        .contains(OrderStatus.PICKED_UP)
        .doesNotContain(OrderStatus.READY, OrderStatus.DELIVERED);
  }

  private static void assertAlreadyRefunded(Order order) {
    assertThatThrownBy(order::recordPaymentReceived)
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(OrderErrorCode.ORDER_ALREADY_REFUNDED));
  }

  @Test
  void transitions_refuseMissingValues() {
    assertThatNullPointerException()
        .isThrownBy(() -> OrderTransitions.next(null, OrderStatus.PENDING));
    assertThatNullPointerException()
        .isThrownBy(() -> OrderTransitions.next(Fulfillment.PICKUP, null));
    assertThatNullPointerException()
        .isThrownBy(() -> OrderTransitions.allowed(Fulfillment.PICKUP, OrderStatus.PENDING, null));
  }
}
