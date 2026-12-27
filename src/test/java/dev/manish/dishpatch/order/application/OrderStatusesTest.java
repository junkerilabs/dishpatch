package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.loyalty.LoyaltyOrders;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.OrderStatusChangeRepository;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Checkout locks the coupon and then the member, so every status change must too, or a cancel and a
 * checkout of one customer could wait for each other (KAN-333). The rest is in OrderStatusesIT.
 */
class OrderStatusesTest {

  private final UUID orderId = UUID.randomUUID();
  private final OrderRepository orders = mock(OrderRepository.class);
  private final LoyaltyOrders loyalty = mock(LoyaltyOrders.class);
  private final CouponUsage coupons = mock(CouponUsage.class);
  private final OrderStatuses statuses =
      new OrderStatuses(
          orders,
          mock(OrderStatusChangeRepository.class),
          mock(ApplicationEventPublisher.class),
          loyalty,
          coupons);

  @BeforeEach
  void savesAsIs() {
    when(orders.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
  }

  @Test
  void cancel_givesTheCouponBackBeforeThePoints() {
    stored(
        Order.place(
            OrderFixtures.customerDelivery(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1")));

    statuses.changeBySystem(orderId, OrderStatus.CANCELLED, "Closed early");

    InOrder order = inOrder(coupons, loyalty);
    order.verify(coupons).release(orderId);
    order.verify(loyalty).cancel(orderId);
  }

  @Test
  void payment_keepsTheCouponUseBeforeThePointsAreEarned() {
    stored(
        Order.place(
            OrderFixtures.customerPickupPaidOnline(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1")));

    statuses.recordPaymentReceived(orderId);

    InOrder order = inOrder(coupons, loyalty);
    order.verify(coupons).markUsed(orderId);
    order.verify(loyalty).earn(orderId);
  }

  @Test
  void advance_movesTheOrderOnlyWhereItsStatesAllow() {
    Order order =
        Order.place(
            OrderFixtures.customerDelivery(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1"));
    stored(order);
    statuses.changeBySystem(orderId, OrderStatus.CONFIRMED, "Accepted");

    statuses.advance(orderId, OrderStatus.OUT_FOR_DELIVERY, "Picked up");
    assertThat(order.getStatus()).isEqualTo(OrderStatus.OUT_FOR_DELIVERY);
    // A repeat, and a report after the order was cancelled, change nothing.
    statuses.advance(orderId, OrderStatus.OUT_FOR_DELIVERY, "Picked up");
    statuses.changeBySystem(orderId, OrderStatus.CANCELLED, "Customer called");
    statuses.advance(orderId, OrderStatus.DELIVERED, "Dropped off");
    assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
  }

  private void stored(Order order) {
    ReflectionTestUtils.setField(order, "id", orderId);
    when(orders.findById(orderId)).thenReturn(Optional.of(order));
  }
}
