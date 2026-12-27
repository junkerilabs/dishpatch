package dev.manish.dishpatch.delivery.application;

import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.LOCATION;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.ORDER;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.delivery;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.report;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import dev.manish.dishpatch.delivery.domain.Delivery;
import dev.manish.dishpatch.delivery.infrastructure.DeliveryRepository;
import dev.manish.dishpatch.order.DeliveredOrders;
import dev.manish.dishpatch.order.DeliveryStatus;
import dev.manish.dishpatch.order.OrderDeliveryChanged;
import dev.manish.dishpatch.order.OrderStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.ApplicationEventPublisher;

class DeliveryRecordsTest {

  private static final Instant NOW = Instant.parse("2026-12-26T18:00:00Z");

  private final DeliveryRepository deliveries = mock(DeliveryRepository.class);
  private final DeliveredOrders orders = mock(DeliveredOrders.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final DeliveryRecords records =
      new DeliveryRecords(deliveries, orders, events, Clock.fixed(NOW, ZoneOffset.UTC));

  @BeforeEach
  void savesAsIs() {
    given(deliveries.saveAndFlush(any())).willAnswer(call -> call.getArgument(0));
  }

  @ParameterizedTest
  @CsvSource({
    "PICKED_UP, OUT_FOR_DELIVERY",
    "DRIVER_AT_DROPOFF, OUT_FOR_DELIVERY",
    "DELIVERED, DELIVERED"
  })
  void change_toStatusTheCustomerWaitsFor_movesTheOrderAndTellsListeners(
      DeliveryStatus reported, OrderStatus moved) {
    Delivery delivery = stored(DeliveryStatus.DRIVER_AT_PICKUP);

    records.change(delivery.getId(), d -> d.follow(report(reported)));

    verify(orders).advance(ORDER, moved, DeliveryRecords.REPORTED_BY_DOORDASH);
    verify(events).publishEvent(new OrderDeliveryChanged(ORDER, LOCATION, reported.name(), NOW));
  }

  @Test
  void change_withTheSameStatus_tellsNobody() {
    Delivery delivery = stored(DeliveryStatus.PICKED_UP);

    records.change(delivery.getId(), d -> d.follow(report(DeliveryStatus.PICKED_UP)));

    verifyNoInteractions(orders, events);
  }

  @Test
  void cancelledByDoorDash_leavesTheOrderToStaff() {
    Delivery delivery = stored(DeliveryStatus.DRIVER_ASSIGNED);

    records.change(delivery.getId(), d -> d.follow(report(DeliveryStatus.CANCELLED)));

    verifyNoInteractions(orders);
    verify(events).publishEvent(new OrderDeliveryChanged(ORDER, LOCATION, "CANCELLED", NOW));
    verifyNoMoreInteractions(events);
  }

  @Test
  void request_savesTheDeliveryBeforeDoorDashIsAsked_andTheOrderShowsIt() {
    Delivery requested = records.request(LOCATION, ORDER);
    given(deliveries.findByOrderId(ORDER)).willReturn(Optional.of(requested));

    assertThat(records.find(ORDER).orElseThrow().status()).isEqualTo(DeliveryStatus.REQUESTED);
    verify(events).publishEvent(new OrderDeliveryChanged(ORDER, LOCATION, "REQUESTED", NOW));
  }

  private Delivery stored(DeliveryStatus status) {
    Delivery delivery = delivery(status);
    given(deliveries.findById(delivery.getId())).willReturn(Optional.of(delivery));
    return delivery;
  }
}
