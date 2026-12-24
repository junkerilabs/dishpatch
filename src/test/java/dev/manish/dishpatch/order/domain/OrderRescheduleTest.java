package dev.manish.dishpatch.order.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

/** An order for a later time in the kitchen's plan (KAN-301). */
class OrderRescheduleTest {

  private static final Instant WANTED = OrderFixtures.PLACED_AT.plus(Duration.ofDays(1));
  private static final Instant KITCHEN = WANTED.minusSeconds(1800);
  private static final NewOrder.Schedule LATER =
      new NewOrder.Schedule(WANTED.plusSeconds(3600), KITCHEN.plusSeconds(3600), Optional.empty());

  @ParameterizedTest
  @EnumSource(names = {"PENDING", "CONFIRMED"})
  void orderTheKitchenHasNotStarted_movesToTheNewTime(OrderStatus status) {
    Order order = in(scheduledCash(), status);

    order.reschedule(LATER);

    assertThat(order.getRequestedTime()).contains(LATER.requestedTime());
    assertThat(order.getKitchenAt()).contains(LATER.kitchenAt());
    assertThat(order.getStatus()).isEqualTo(status);
  }

  @ParameterizedTest
  @EnumSource(
      mode = EnumSource.Mode.EXCLUDE,
      names = {"PENDING", "CONFIRMED"})
  void orderStartedOrOver_doesNotMove(OrderStatus status) {
    refused(in(scheduledCash(), status), OrderErrorCode.ORDER_RESCHEDULE_TOO_LATE);
  }

  @Test
  void orderForAsSoonAsPossible_hasNoTimeToMove() {
    Order order = Order.place(cash());

    assertThat(order.getKitchenAt()).isEmpty();
    refused(order, OrderErrorCode.ORDER_NOT_SCHEDULED);
  }

  @Test
  void onlineOrder_movesOnlyOnceItsPaymentArrived() {
    Order order =
        Order.place(
            OrderFixtures.scheduled(
                OrderFixtures.customerPickupPaidOnline(
                    UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-2"),
                WANTED,
                KITCHEN));
    refused(order, OrderErrorCode.ORDER_NOT_PAID);

    order.recordPaymentReceived();
    order.reschedule(LATER);

    assertThat(order.getRequestedTime()).contains(LATER.requestedTime());
  }

  @Test
  void startingEarly_bringsTheKitchenTimeForward_andStartingLateLeavesIt() {
    Order early = scheduledCash();
    early.startInKitchen(KITCHEN.minusSeconds(600));
    assertThat(early.getKitchenAt()).contains(KITCHEN.minusSeconds(600));

    Order late = scheduledCash();
    late.startInKitchen(KITCHEN.plusSeconds(600));
    assertThat(late.getKitchenAt()).contains(KITCHEN);

    Order soon = Order.place(cash());
    soon.startInKitchen(KITCHEN);
    assertThat(soon.getKitchenAt()).isEmpty();
  }

  @Test
  void schedule_startsInTheKitchenNoLaterThanTheOrderIsWanted() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new NewOrder.Schedule(WANTED, WANTED.plusSeconds(1), Optional.empty()));
  }

  private static void refused(Order order, OrderErrorCode code) {
    assertThatThrownBy(() -> order.reschedule(LATER))
        .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  private static Order scheduledCash() {
    return Order.place(OrderFixtures.scheduled(cash(), WANTED, KITCHEN));
  }

  private static NewOrder cash() {
    return OrderFixtures.customerDelivery(
        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1");
  }

  private static Order in(Order order, OrderStatus status) {
    ReflectionTestUtils.setField(order, "status", status);
    return order;
  }
}
