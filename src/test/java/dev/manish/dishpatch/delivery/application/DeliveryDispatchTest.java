package dev.manish.dishpatch.delivery.application;

import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.CREDENTIALS;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.GUEST;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.GUEST_FEE;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.LOCATION;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.ORDER;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.delivery;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.order;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.report;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.delivery.domain.Delivery;
import dev.manish.dishpatch.delivery.domain.DeliveryJob;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashDrive;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashException;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashException.Refusal;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashFailures;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.order.DeliveryStatus;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.shared.Money;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

class DeliveryDispatchTest {

  private static final Instant NOW = Instant.parse("2026-12-26T18:00:00Z");

  private final OrderLookup orders = mock(OrderLookup.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final LocationOrdering ordering = mock(LocationOrdering.class);
  private final LocationIntegrations integrations = mock(LocationIntegrations.class);
  private final DoorDashDrive doorDash = mock(DoorDashDrive.class);
  private final DeliveryRecords records = mock(DeliveryRecords.class);
  private final DeliveryCancellation cancellation = mock(DeliveryCancellation.class);
  private final DeliveryDispatch dispatch =
      new DeliveryDispatch(
          orders,
          locations,
          ordering,
          integrations,
          doorDash,
          records,
          cancellation,
          Clock.fixed(NOW, ZoneOffset.UTC));
  private final Delivery delivery = delivery(DeliveryStatus.REQUESTED);

  @BeforeEach
  void connected() {
    given(integrations.isOn(LOCATION, IntegrationProvider.DOORDASH)).willReturn(true);
    given(integrations.credentials(LOCATION, IntegrationProvider.DOORDASH))
        .willReturn(Optional.of(CREDENTIALS));
    given(records.request(LOCATION, ORDER, GUEST_FEE)).willReturn(delivery);
    given(records.change(eq(delivery.getId()), any()))
        .willAnswer(call -> {
          call.<Consumer<Delivery>>getArgument(1).accept(delivery);
          return delivery;
        });
    given(ordering.deliveryPreparation(LOCATION)).willReturn(Duration.ofMinutes(30));
    given(locations.find(LOCATION))
        .willReturn(
            Optional.of(
                new LocationProfiles.LocationProfile(
                    LOCATION,
                    "Downtown",
                    new LocationProfiles.Address(
                        "1 Main St", "Unit 2", "New York", "NY", "10001", "US"),
                    "+12125550100",
                    ZoneId.of("America/New_York"),
                    Currency.getInstance("USD"),
                    true)));
  }

  @Test
  void paidDeliveryOrder_isBookedForWhenTheFoodIsReady() {
    ordered(OrderStatus.CONFIRMED, OrderView.Payment.PAID);
    given(doorDash.create(eq(CREDENTIALS), any()))
        .willReturn(report(DeliveryStatus.WAITING_FOR_DRIVER));

    dispatch.dispatch(ORDER);

    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.WAITING_FOR_DRIVER);
    DeliveryJob job = booked();
    assertThat(job.externalId()).isEqualTo(delivery.getId().toString());
    assertThat(job.pickup().address()).isEqualTo("1 Main St, Unit 2, New York, NY 10001");
    assertThat(job.dropoff().address()).isEqualTo("5 Elm St, New York, NY 10002");
    assertThat(job.dropoff().phone()).isEqualTo(GUEST.phone().orElseThrow());
    assertThat(job.instructions()).isEqualTo("Ring twice");
    assertThat(job.tip().minorUnits()).isEqualTo(125);
    assertThat(job.readyAt()).contains(NOW.plusSeconds(1800));
    verify(doorDash, never()).find(any(), any());
    verifyNoInteractions(cancellation);
  }

  @Test
  void readyOrder_isBookedForAsSoonAsPossible_andLaterOrderForItsTime() {
    given(doorDash.create(eq(CREDENTIALS), any()))
        .willReturn(report(DeliveryStatus.WAITING_FOR_DRIVER));
    ordered(OrderStatus.READY, OrderView.Payment.PAID);
    dispatch.dispatch(ORDER);
    assertThat(booked().readyAt()).isEmpty();

    clearInvocations(doorDash);
    given(orders.find(ORDER))
        .willReturn(
            Optional.of(
                order(OrderStatus.PREPARING, OrderView.Payment.PAID, true, Optional.of(NOW))));
    dispatch.dispatch(ORDER);
    assertThat(booked().readyAt()).contains(NOW.plusSeconds(1800));
  }

  @ParameterizedTest
  @CsvSource({
    "CONFIRMED, CASH_DUE",
    "CONFIRMED, REFUNDED",
    "PENDING, PAID",
    "OUT_FOR_DELIVERY, PAID",
    "DELIVERED, PAID"
  })
  void orderNoDriverIsDueFor_isLeftToTheRestaurant(OrderStatus status, OrderView.Payment payment) {
    ordered(status, payment);

    dispatch.dispatch(ORDER);

    verify(records, never()).request(any(), any(), any());
    verifyNoInteractions(doorDash);
  }

  @Test
  void locationWithDoorDashOff_deliversAsItAlwaysHas() {
    ordered(OrderStatus.CONFIRMED, OrderView.Payment.PAID);
    given(integrations.isOn(LOCATION, IntegrationProvider.DOORDASH)).willReturn(false);

    dispatch.dispatch(ORDER);

    verify(records, never()).request(any(), any(), any());
    verifyNoInteractions(doorDash);
  }

  @Test
  void lostAnswer_isLookedUpOnTheNextRun_soNoSecondDriverIsBooked() {
    ordered(OrderStatus.CONFIRMED, OrderView.Payment.PAID);
    given(doorDash.create(eq(CREDENTIALS), any())).willThrow(DoorDashFailures.unavailable());

    assertThatExceptionOfType(DoorDashException.Unavailable.class)
        .isThrownBy(() -> dispatch.dispatch(ORDER));
    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.REQUESTED);
    assertThat(delivery.getProblem()).contains(DeliveryDispatch.TRYING_AGAIN);

    given(records.forOrder(ORDER)).willReturn(Optional.of(delivery));
    given(doorDash.find(CREDENTIALS, delivery.getExternalId()))
        .willReturn(Optional.of(report(DeliveryStatus.DRIVER_ASSIGNED)));
    dispatch.dispatch(ORDER);

    booked();
    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.DRIVER_ASSIGNED);
    assertThat(delivery.getProblem()).isEmpty();
    // A repeated event finds it booked.
    dispatch.dispatch(ORDER);
    booked();
  }

  @Test
  void idDoorDashHasAlready_isThisDelivery_soStaffSendNobodyElse() {
    ordered(OrderStatus.CONFIRMED, OrderView.Payment.PAID);
    given(records.forOrder(ORDER)).willReturn(Optional.of(delivery));
    given(doorDash.find(CREDENTIALS, delivery.getExternalId()))
        .willReturn(Optional.empty())
        .willReturn(Optional.of(report(DeliveryStatus.DRIVER_ASSIGNED)));
    given(doorDash.create(eq(CREDENTIALS), any()))
        .willThrow(DoorDashFailures.refused(Refusal.CONFLICT, "Duplicate delivery ID"));

    dispatch.dispatch(ORDER);

    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.DRIVER_ASSIGNED);
    assertThat(delivery.getProblem()).isEmpty();
  }

  @Test
  void idDoorDashHasAlreadyButDoesNotShow_tellsStaffToLookFirst() {
    ordered(OrderStatus.CONFIRMED, OrderView.Payment.PAID);
    given(doorDash.find(CREDENTIALS, delivery.getExternalId())).willReturn(Optional.empty());
    given(doorDash.create(eq(CREDENTIALS), any()))
        .willThrow(DoorDashFailures.refused(Refusal.CONFLICT, "Duplicate delivery ID"));

    dispatch.dispatch(ORDER);

    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.FAILED);
    assertThat(delivery.getProblem()).contains(DeliveryDispatch.NO_ANSWER);
  }

  /** The order came to 10.25 with a tip of 1.25, so up to 9.00 back leaves the tip whole. */
  @ParameterizedTest
  @CsvSource({"5.00, 125", "9.00, 125", "9.01, 124", "10.00, 25"})
  void partlyRefundedOrder_passesOnNoMoreTipThanIsLeft(String refunded, long tip) {
    given(orders.find(ORDER))
        .willReturn(
            Optional.of(
                order(
                    OrderStatus.CONFIRMED,
                    OrderView.Payment.PARTIALLY_REFUNDED,
                    true,
                    Optional.empty(),
                    Money.of(refunded, "USD"))));
    given(doorDash.create(eq(CREDENTIALS), any()))
        .willReturn(report(DeliveryStatus.WAITING_FOR_DRIVER));

    dispatch.dispatch(ORDER);

    assertThat(booked().tip().minorUnits()).isEqualTo(tip);
  }

  @Test
  void cancelledBeforeTheNextRun_isNotBookedAnyMore() {
    ordered(OrderStatus.CANCELLED, OrderView.Payment.PAID);
    given(records.forOrder(ORDER)).willReturn(Optional.of(delivery));
    given(doorDash.find(CREDENTIALS, delivery.getExternalId())).willReturn(Optional.empty());

    dispatch.dispatch(ORDER);

    verify(doorDash, never()).create(any(), any());
    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.CANCELLED);
  }

  @Test
  void cancelledWhileDoorDashWasAsked_isCancelledStraightAway() {
    given(orders.find(ORDER))
        .willReturn(Optional.of(order(OrderStatus.CONFIRMED, OrderView.Payment.PAID)))
        .willReturn(Optional.of(order(OrderStatus.CANCELLED, OrderView.Payment.PAID)));
    given(doorDash.create(eq(CREDENTIALS), any()))
        .willReturn(report(DeliveryStatus.WAITING_FOR_DRIVER));

    dispatch.dispatch(ORDER);

    verify(cancellation).cancel(ORDER);
  }

  @ParameterizedTest
  @CsvSource({
    "NOT_DELIVERABLE, can't make this delivery: Too far",
    "INVALID, refused this delivery: Too far",
    "CREDENTIALS, did not accept this location's access key. Send"
  })
  void refusal_isNotRetried_andTellsStaffWhatToDo(Refusal refusal, String told) {
    ordered(OrderStatus.CONFIRMED, OrderView.Payment.PAID);
    given(doorDash.create(eq(CREDENTIALS), any()))
        .willThrow(DoorDashFailures.refused(refusal, "Too far"));

    dispatch.dispatch(ORDER);

    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.FAILED);
    assertThat(delivery.getProblem().orElseThrow()).contains(told);
  }

  @Test
  void disconnectedOrNeverAnswered_tellsStaff() {
    ordered(OrderStatus.CONFIRMED, OrderView.Payment.PAID);
    given(records.forOrder(ORDER)).willReturn(Optional.of(delivery));
    dispatch.gaveUp(ORDER);
    assertThat(delivery.getProblem()).contains(DeliveryDispatch.NO_ANSWER);

    Delivery other = delivery(DeliveryStatus.REQUESTED);
    given(records.forOrder(ORDER)).willReturn(Optional.of(other));
    given(records.change(eq(other.getId()), any()))
        .willAnswer(call -> {
          call.<Consumer<Delivery>>getArgument(1).accept(other);
          return other;
        });
    given(integrations.credentials(LOCATION, IntegrationProvider.DOORDASH))
        .willReturn(Optional.empty());
    dispatch.dispatch(ORDER);
    assertThat(other.getProblem()).contains(DeliveryDispatch.DISCONNECTED);
  }

  private void ordered(OrderStatus status, OrderView.Payment payment) {
    given(orders.find(ORDER)).willReturn(Optional.of(order(status, payment)));
  }

  /** The one booking DoorDash was asked for. */
  private DeliveryJob booked() {
    ArgumentCaptor<DeliveryJob> job = ArgumentCaptor.forClass(DeliveryJob.class);
    verify(doorDash).create(eq(CREDENTIALS), job.capture());
    return job.getValue();
  }
}
