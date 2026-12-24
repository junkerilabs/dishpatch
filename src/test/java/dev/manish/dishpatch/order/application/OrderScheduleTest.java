package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.cart.CartChecks;
import dev.manish.dishpatch.cart.CartErrorCode;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderTimeChanged;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

class OrderScheduleTest {

  private static final Instant WANTED = OrderFixtures.PLACED_AT.plusSeconds(86_400);
  private static final Instant NEW_TIME = WANTED.plusSeconds(3600);
  private static final IfMatch FRESH = IfMatch.require("\"0\"");

  private final UUID orderId = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private final StaffMember staff = StaffMember.at(UUID.randomUUID(), Set.of(location));
  private final OrderRepository orders = mock(OrderRepository.class);
  private final CartChecks times = mock(CartChecks.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final OrderSchedule schedule = new OrderSchedule(orders, times, events);
  private final Order order =
      Order.place(
          OrderFixtures.scheduled(
              OrderFixtures.customerDelivery(
                  location, UUID.randomUUID(), UUID.randomUUID(), "MS-1"),
              WANTED,
              WANTED.minusSeconds(1800)));

  @BeforeEach
  void savedOrder() {
    when(orders.findById(orderId)).thenReturn(Optional.of(order));
    when(times.checkTime(location, Fulfillment.DELIVERY, NEW_TIME))
        .thenReturn(NEW_TIME.minusSeconds(1800));
  }

  @Test
  void move_savesTheNewTime_andTellsTheRestAndTheAuditLog() {
    schedule.move(orderId, NEW_TIME, FRESH, staff);

    assertThat(order.getRequestedTime()).contains(NEW_TIME);
    assertThat(order.getKitchenAt()).contains(NEW_TIME.minusSeconds(1800));
    verify(orders).saveAndFlush(order);
    verify(events).publishEvent(new OrderTimeChanged(orderId, location, NEW_TIME));
    verify(events)
        .publishEvent(
            new AuditEvent(
                "ORDER_TIME_CHANGED",
                AuditEvent.Outcome.SUCCESS,
                staff.userId(),
                "order",
                orderId.toString()));
  }

  @Test
  void move_toTheSameTime_changesNothing() {
    schedule.move(orderId, WANTED, FRESH, staff);

    verify(orders, never()).saveAndFlush(any());
    verifyNoInteractions(events, times);
  }

  @Test
  void move_toTimeNotOffered_orElsewhere_orWithAnOldVersion_isRefused() {
    when(times.checkTime(location, Fulfillment.DELIVERY, NEW_TIME))
        .thenThrow(new DomainException(CartErrorCode.REQUESTED_TIME_NOT_AVAILABLE, "Closed"));
    assertThatThrownBy(() -> schedule.move(orderId, NEW_TIME, FRESH, staff))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(CartErrorCode.REQUESTED_TIME_NOT_AVAILABLE));

    StaffMember elsewhere = StaffMember.at(UUID.randomUUID(), Set.of(UUID.randomUUID()));
    assertThatThrownBy(() -> schedule.move(orderId, NEW_TIME, FRESH, elsewhere))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));
    IfMatch stale = IfMatch.require("\"7\"");
    assertThatThrownBy(() -> schedule.move(orderId, NEW_TIME, stale, staff))
        .isInstanceOf(DomainException.class);

    assertThat(order.getRequestedTime()).contains(WANTED);
    verifyNoInteractions(events);
  }
}
