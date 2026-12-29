package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderStatusChange;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.OrderStatusChangeRepository;
import dev.manish.dishpatch.pricing.OrderChannel;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

class OrderPlacementTest {

  private final UUID orderId = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private final OrderRepository orders = mock(OrderRepository.class);
  private final OrderStatusChangeRepository history = mock(OrderStatusChangeRepository.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final OrderPlacement placement = new OrderPlacement(orders, history, events);

  @Test
  void place_savesTheOrderItsFirstHistoryEntryAndPublishesOrderPlaced() {
    when(orders.saveAndFlush(any()))
        .thenAnswer(call -> {
          Order order = call.getArgument(0);
          ReflectionTestUtils.setField(order, "id", orderId);
          return order;
        });

    Order saved =
        placement.place(
            OrderFixtures.customerDelivery(location, UUID.randomUUID(), UUID.randomUUID(), "MS-1"));

    assertThat(saved.getId()).isEqualTo(orderId);
    ArgumentCaptor<OrderStatusChange> first = ArgumentCaptor.forClass(OrderStatusChange.class);
    verify(history).save(first.capture());
    assertThat(first.getValue().getFromStatus()).isEmpty();
    assertThat(first.getValue().getToStatus()).isEqualTo(OrderStatus.PENDING);
    verify(events)
        .publishEvent(
            new OrderPlaced(orderId, location, OrderFixtures.PLACED_AT, OrderChannel.WEBSITE));
  }
}
