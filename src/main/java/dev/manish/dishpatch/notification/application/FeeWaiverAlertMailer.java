package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.identity.OwnerContacts.OwnerContact;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Sends the {@code fee-waiver} email when its task runs (KAN-233): why the monthly plan stops
 * turning the service fee off, and when customers see the fee again. Nothing is sent when the
 * location was archived meanwhile or the owner is no longer an active owner.
 */
@Service
public class FeeWaiverAlertMailer {

  private static final Logger LOG = LoggerFactory.getLogger(FeeWaiverAlertMailer.class);

  private final OwnerContacts owners;
  private final LocationProfiles locations;
  private final Mailer mailer;

  /**
   * Creates the mailer.
   *
   * @param owners the restaurant's owners
   * @param locations the restaurant's locations
   * @param mailer renders and sends the message
   */
  public FeeWaiverAlertMailer(OwnerContacts owners, LocationProfiles locations, Mailer mailer) {
    this.owners = owners;
    this.locations = locations;
    this.mailer = mailer;
  }

  /**
   * Sends the email of one task.
   *
   * @param task what happened, and the owner
   */
  public void send(FeeWaiverAlertTask task) {
    Optional<OwnerContact> owner = owners.activeOwner(task.ownerId());
    Optional<LocationProfile> location = locations.find(task.locationId());
    if (owner.isEmpty() || location.isEmpty()) {
      LOG.info(
          "Skipped the fee notice for location {}: it or the owner is gone", task.locationId());
      return;
    }
    LocationProfile place = location.get();
    mailer.send(
        MailMessage.toTeam(
            owner.get().email(),
            subject(task, place),
            "fee-waiver",
            Map.of(
                "name", owner.get().name(),
                "location", place.name(),
                "reason", task.reason().name(),
                "endsAt", EmailTimes.formatWithYear(task.endsAt(), place.timeZone()))));
  }

  private static String subject(FeeWaiverAlertTask task, LocationProfile place) {
    return switch (task.reason()) {
      case CANCELED -> "The monthly plan for %s was cancelled".formatted(place.name());
      case PAYMENT_FAILED ->
          "The payment for the monthly plan of %s failed".formatted(place.name());
      case ENDED -> "The monthly plan for %s has ended".formatted(place.name());
    };
  }
}
