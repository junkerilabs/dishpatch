package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.identity.OwnerContacts.OwnerContact;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.shared.security.DeviceKind;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Sends the {@code program-stopped} email when its task runs (KAN-440): which program stopped,
 * since when, and what doesn't arrive meanwhile. Nothing is sent when the location was archived
 * since or the owner is no longer an active owner.
 */
@Service
public class ProgramStoppedMailer {

  private static final Logger LOG = LoggerFactory.getLogger(ProgramStoppedMailer.class);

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
  public ProgramStoppedMailer(OwnerContacts owners, LocationProfiles locations, Mailer mailer) {
    this.owners = owners;
    this.locations = locations;
    this.mailer = mailer;
  }

  /**
   * Sends the email of one task.
   *
   * @param task what stopped, and the owner
   */
  public void send(ProgramStoppedTask task) {
    Optional<OwnerContact> owner = owners.activeOwner(task.ownerId());
    Optional<LocationProfile> location = locations.find(task.locationId());
    if (owner.isEmpty() || location.isEmpty()) {
      LOG.info(
          "Skipped the notice of program {}: its location or the owner is gone", task.programId());
      return;
    }
    LocationProfile place = location.get();
    mailer.send(
        MailMessage.toTeam(
            owner.get().email(),
            "%s at %s has stopped".formatted(task.programName(), place.name()),
            "program-stopped",
            Map.of(
                "name", owner.get().name(),
                "location", place.name(),
                "program", task.programName(),
                "readsEmail", task.kind() == DeviceKind.ORDER_READER,
                "since", EmailTimes.format(task.since(), place.timeZone()),
                "problem", task.problem())));
  }
}
