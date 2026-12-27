package dev.manish.dishpatch.delivery.application;

import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.CREDENTIALS;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.LOCATION;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.ORDER;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.delivery;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.report;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.delivery.domain.Delivery;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashDrive;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashException;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashException.Refusal;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashFailures;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.order.DeliveryStatus;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DeliveryCancellationTest {

  private final LocationIntegrations integrations = mock(LocationIntegrations.class);
  private final DoorDashDrive doorDash = mock(DoorDashDrive.class);
  private final DeliveryRecords records = mock(DeliveryRecords.class);
  private final DeliveryCancellation cancellation =
      new DeliveryCancellation(integrations, doorDash, records);

  @Test
  void bookedDelivery_isCancelledAtDoorDash() {
    Delivery delivery = stored(DeliveryStatus.WAITING_FOR_DRIVER);
    given(doorDash.cancel(CREDENTIALS, delivery.getExternalId()))
        .willReturn(report(DeliveryStatus.CANCELLED));

    cancellation.cancel(ORDER);

    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.CANCELLED);
    assertThat(delivery.getProblem()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(
      value = DeliveryStatus.class,
      names = {"REQUESTED", "DELIVERED", "CANCELLED"})
  void deliveryBeingBookedOrOver_isLeftAlone(DeliveryStatus status) {
    stored(status);

    cancellation.cancel(ORDER);

    verifyNoInteractions(doorDash);
  }

  @Test
  void driverAlreadyAssigned_tellsStaffWhoToCall_andTriesAgain() {
    Delivery delivery = stored(DeliveryStatus.DRIVER_ASSIGNED);
    refuses(delivery, Refusal.CONFLICT);
    given(doorDash.find(CREDENTIALS, delivery.getExternalId()))
        .willReturn(Optional.of(report(DeliveryStatus.DRIVER_ASSIGNED)));

    assertThatExceptionOfType(DoorDashException.Refused.class)
        .isThrownBy(() -> cancellation.cancel(ORDER));

    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.DRIVER_ASSIGNED);
    assertThat(delivery.getProblem().orElseThrow()).contains("support", "1343593362");
  }

  @ParameterizedTest
  @EnumSource(
      value = DeliveryStatus.class,
      names = {"DELIVERED", "CANCELLED"})
  void tooLateBecauseItIsOver_recordsTheOutcome(DeliveryStatus outcome) {
    Delivery delivery = stored(DeliveryStatus.PICKED_UP);
    refuses(delivery, Refusal.CONFLICT);
    given(doorDash.find(CREDENTIALS, delivery.getExternalId()))
        .willReturn(Optional.of(report(outcome)));

    cancellation.cancel(ORDER);

    assertThat(delivery.getStatus()).isEqualTo(outcome);
    assertThat(delivery.getProblem()).isEmpty();
  }

  @Test
  void deliveryDoorDashDoesNotKnow_needsNoCancelling() {
    Delivery delivery = stored(DeliveryStatus.WAITING_FOR_DRIVER);
    refuses(delivery, Refusal.UNKNOWN_DELIVERY);

    cancellation.cancel(ORDER);

    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.CANCELLED);
  }

  @Test
  void outageOrWrongKey_isTriedAgain() {
    Delivery delivery = stored(DeliveryStatus.WAITING_FOR_DRIVER);
    given(doorDash.cancel(CREDENTIALS, delivery.getExternalId()))
        .willThrow(DoorDashFailures.unavailable())
        .willThrow(DoorDashFailures.refused(Refusal.CREDENTIALS, ""));

    assertThatExceptionOfType(DoorDashException.Unavailable.class)
        .isThrownBy(() -> cancellation.cancel(ORDER));
    assertThat(delivery.getProblem()).contains(DeliveryCancellation.NOT_YET);

    assertThatExceptionOfType(DoorDashException.Refused.class)
        .isThrownBy(() -> cancellation.cancel(ORDER));
    assertThat(delivery.getProblem()).contains(DeliveryCancellation.KEY_REFUSED);
  }

  @Test
  void failedBookingDoorDashMadeAfterAll_isCancelledOnceItAnswers() {
    Delivery delivery = stored(DeliveryStatus.FAILED);
    delivery.notice(DeliveryDispatch.NO_ANSWER);
    given(doorDash.cancel(CREDENTIALS, delivery.getExternalId()))
        .willThrow(DoorDashFailures.unavailable())
        .willReturn(report(DeliveryStatus.CANCELLED));

    assertThatExceptionOfType(DoorDashException.Unavailable.class)
        .isThrownBy(() -> cancellation.cancel(ORDER));
    assertThat(delivery.getProblem()).contains(DeliveryDispatch.NO_ANSWER);

    cancellation.cancel(ORDER);
    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.CANCELLED);
  }

  @Test
  void failedBookingWithWrongKey_isNotTriedAgain() {
    Delivery delivery = stored(DeliveryStatus.FAILED);
    delivery.notice("Send the order another way.");
    refuses(delivery, Refusal.CREDENTIALS);

    cancellation.cancel(ORDER);

    assertThat(delivery.getProblem()).contains("Send the order another way.");
  }

  @Test
  void disconnectedAccount_sendsStaffToThePortal() {
    Delivery delivery = stored(DeliveryStatus.WAITING_FOR_DRIVER);
    given(integrations.credentials(LOCATION, IntegrationProvider.DOORDASH))
        .willReturn(Optional.empty());

    cancellation.cancel(ORDER);

    assertThat(delivery.getProblem()).contains(DeliveryCancellation.DISCONNECTED);
  }

  private void refuses(Delivery delivery, Refusal refusal) {
    given(doorDash.cancel(CREDENTIALS, delivery.getExternalId()))
        .willThrow(DoorDashFailures.refused(refusal, ""));
  }

  private Delivery stored(DeliveryStatus status) {
    Delivery delivery = delivery(status);
    given(records.forOrder(ORDER)).willReturn(Optional.of(delivery));
    given(records.change(eq(delivery.getId()), any()))
        .willAnswer(call -> {
          call.<Consumer<Delivery>>getArgument(1).accept(delivery);
          return delivery;
        });
    given(integrations.credentials(LOCATION, IntegrationProvider.DOORDASH))
        .willReturn(Optional.of(CREDENTIALS));
    return delivery;
  }
}
