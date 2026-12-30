package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.identity.OwnerContacts.OwnerContact;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.payment.PaymentAccountStopped.Reason;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Sends the {@code payment-account-stopped} email when its task runs: card payments at a location
 * stopped, cash ordering still works, and what the owner can do next. Nothing is sent when the
 * owner is no longer an active owner or the location is gone.
 */
@Service
public class PaymentAccountAlertMailer {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentAccountAlertMailer.class);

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
  public PaymentAccountAlertMailer(
      OwnerContacts owners, LocationProfiles locations, Mailer mailer) {
    this.owners = owners;
    this.locations = locations;
    this.mailer = mailer;
  }

  /** The subject line, which tells a pause from a disconnection before the email is opened. */
  static String subject(Reason reason, String location) {
    return reason == Reason.DISCONNECTED
        ? "Stripe was disconnected at %s".formatted(location)
        : "Card payments are paused at %s".formatted(location);
  }

  /**
   * Sends the email of one task.
   *
   * @param task the location, the owner and why payments stopped
   */
  public void send(PaymentAccountAlertTask task) {
    Optional<OwnerContact> owner = owners.activeOwner(task.ownerId());
    Optional<LocationProfile> location = locations.find(task.locationId());
    if (owner.isEmpty() || location.isEmpty()) {
      LOG.info(
          "Skipped the card payment alert for location {}: the owner or the location is gone",
          task.locationId());
      return;
    }
    LocationProfile place = location.get();
    mailer.send(
        MailMessage.toTeam(
            owner.get().email(),
            subject(task.reason(), place.name()),
            "payment-account-stopped",
            Map.of(
                "name", owner.get().name(),
                "location", place.name(),
                "disconnected", task.reason() == Reason.DISCONNECTED)));
  }
}
