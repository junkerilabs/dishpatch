package dev.manish.dishpatch.delivery.application;

import dev.manish.dishpatch.delivery.domain.Delivery;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashDrive;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashException;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.LocationIntegrations;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Brings a delivery up to date after a webhook (KAN-151). It asks DoorDash where the delivery
 * stands rather than believing the webhook, which DoorDash does not sign and may send late, twice
 * or out of order.
 */
@Service
public class DeliveryUpdates {

  private final LocationIntegrations integrations;
  private final DoorDashDrive doorDash;
  private final DeliveryRecords records;

  /**
   * Creates the service.
   *
   * @param integrations reads the location's DoorDash account
   * @param doorDash calls DoorDash
   * @param records saves deliveries
   */
  DeliveryUpdates(
      LocationIntegrations integrations, DoorDashDrive doorDash, DeliveryRecords records) {
    this.integrations = integrations;
    this.doorDash = doorDash;
    this.records = records;
  }

  /**
   * Reads a delivery from DoorDash and records what changed. One that is over is left alone.
   *
   * @param deliveryId the delivery
   * @throws DoorDashException when DoorDash did not say, so the task runs again
   */
  public void refresh(UUID deliveryId) {
    Delivery delivery = records.byId(deliveryId).orElse(null);
    if (delivery == null || delivery.getStatus().isFinal()) {
      return;
    }
    integrations
        .credentials(delivery.getLocationId(), IntegrationProvider.DOORDASH)
        .flatMap(credentials -> doorDash.find(credentials, delivery.getExternalId()))
        .ifPresent(report -> records.change(deliveryId, d -> d.follow(report)));
  }
}
