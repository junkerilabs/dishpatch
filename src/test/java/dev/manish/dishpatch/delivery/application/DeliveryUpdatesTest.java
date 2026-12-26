package dev.manish.dishpatch.delivery.application;

import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.CREDENTIALS;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.LOCATION;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.delivery;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.report;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.delivery.domain.Delivery;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashDrive;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.order.DeliveryStatus;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DeliveryUpdatesTest {

  private final LocationIntegrations integrations = mock(LocationIntegrations.class);
  private final DoorDashDrive doorDash = mock(DoorDashDrive.class);
  private final DeliveryRecords records = mock(DeliveryRecords.class);
  private final DeliveryUpdates updates = new DeliveryUpdates(integrations, doorDash, records);

  @Test
  void refresh_recordsWhatDoorDashSaysNow() {
    Delivery delivery = stored(DeliveryStatus.DRIVER_ASSIGNED);
    given(integrations.credentials(LOCATION, IntegrationProvider.DOORDASH))
        .willReturn(Optional.of(CREDENTIALS));
    given(doorDash.find(CREDENTIALS, delivery.getExternalId()))
        .willReturn(Optional.of(report(DeliveryStatus.PICKED_UP)));

    updates.refresh(delivery.getId());

    verify(records).change(eq(delivery.getId()), any());
  }

  @Test
  void deliveryThatIsOverUnknownOrDisconnected_isLeftAlone() {
    updates.refresh(stored(DeliveryStatus.DELIVERED).getId());
    updates.refresh(UUID.randomUUID());
    verifyNoInteractions(integrations);

    updates.refresh(stored(DeliveryStatus.DRIVER_ASSIGNED).getId());
    verifyNoInteractions(doorDash);
    verify(records, never()).change(any(), any());
  }

  private Delivery stored(DeliveryStatus status) {
    Delivery delivery = delivery(status);
    given(records.byId(delivery.getId())).willReturn(Optional.of(delivery));
    return delivery;
  }
}
