package dev.manish.dishpatch.delivery.application;

import dev.manish.dishpatch.delivery.domain.Delivery;
import dev.manish.dishpatch.delivery.domain.DeliveryReport;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashDrive;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashException;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashException.Refusal;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.order.DeliveryStatus;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Cancels the DoorDash delivery of a cancelled order (KAN-150). A task runs it and tries again
 * until DoorDash cancelled the delivery or it is over anyway, and staff see what stands in the way.
 */
@Service
public class DeliveryCancellation {

  /** What staff read once a driver is on it, when only DoorDash's support can stop the delivery. */
  static final String DRIVER_ASSIGNED =
      "A driver already has this delivery, so only DoorDash's support can cancel it. Quote %s.";

  /** What staff read when the location no longer has its account connected. */
  static final String DISCONNECTED =
      "DoorDash is no longer connected. Cancel this delivery in your DoorDash portal.";

  /** What staff read while DoorDash does not cancel it. */
  static final String TRYING_AGAIN = "DoorDash has not cancelled this delivery yet. Trying again.";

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
  DeliveryCancellation(
      LocationIntegrations integrations, DoorDashDrive doorDash, DeliveryRecords records) {
    this.integrations = integrations;
    this.doorDash = doorDash;
    this.records = records;
  }

  /**
   * Cancels a cancelled order's delivery, if it has one that is not over. One whose booking is not
   * confirmed yet is left to {@link DeliveryDispatch}, which cancels it once it knows.
   *
   * @param orderId the cancelled order
   * @throws DoorDashException when DoorDash did not cancel it, so the task runs again
   */
  public void cancel(UUID orderId) {
    Optional<Delivery> found =
        records.forOrder(orderId).filter(delivery -> isBooked(delivery.getStatus()));
    if (found.isEmpty()) {
      return;
    }
    Delivery delivery = found.get();
    Optional<IntegrationCredentials> credentials =
        integrations.credentials(delivery.getLocationId(), IntegrationProvider.DOORDASH);
    if (credentials.isEmpty()) {
      records.change(delivery.getId(), d -> d.notice(DISCONNECTED));
      return;
    }
    try {
      doorDash.cancel(credentials.get(), delivery.getExternalId());
      records.change(delivery.getId(), Delivery::callOff);
    } catch (DoorDashException.Refused refused) {
      if (refused.refusal() == Refusal.UNKNOWN_DELIVERY) {
        records.change(delivery.getId(), Delivery::callOff);
      } else if (refused.refusal() != Refusal.CONFLICT || !isOver(credentials.get(), delivery)) {
        records.change(delivery.getId(), d -> d.notice(obstacle(refused.refusal(), d)));
        throw refused;
      }
    } catch (DoorDashException.Unavailable unavailable) {
      records.change(delivery.getId(), d -> d.notice(TRYING_AGAIN));
      throw unavailable;
    }
  }

  private static boolean isBooked(DeliveryStatus status) {
    return !status.isFinal()
        && status != DeliveryStatus.REQUESTED
        && status != DeliveryStatus.FAILED;
  }

  /** Looks at a delivery DoorDash would not cancel, and records it when it is over already. */
  private boolean isOver(IntegrationCredentials credentials, Delivery delivery) {
    DeliveryReport report = doorDash.find(credentials, delivery.getExternalId()).orElse(null);
    if (report == null || report.status().filter(DeliveryStatus.CANCELLED::equals).isPresent()) {
      records.change(delivery.getId(), Delivery::callOff);
      return true;
    }
    return records.change(delivery.getId(), d -> d.follow(report)).getStatus().isFinal();
  }

  private static String obstacle(Refusal refusal, Delivery delivery) {
    return refusal == Refusal.CONFLICT
        ? DRIVER_ASSIGNED.formatted(delivery.getSupportReference().orElse(delivery.getExternalId()))
        : TRYING_AGAIN;
  }
}
