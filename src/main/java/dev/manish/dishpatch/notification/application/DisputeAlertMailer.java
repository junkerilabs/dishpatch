package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.identity.OwnerContacts.OwnerContact;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.payment.DisputeNotices;
import dev.manish.dishpatch.payment.DisputeNotices.DisputeNotice;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Sends the {@code dispute-opened} email when its task runs (KAN-234): the disputed order and
 * amount, when the answer is due and where to give it. Nothing is sent when the dispute closed
 * meanwhile or the owner is no longer an active owner.
 */
@Service
public class DisputeAlertMailer {

  private static final Logger LOG = LoggerFactory.getLogger(DisputeAlertMailer.class);

  private final DisputeNotices disputes;
  private final OwnerContacts owners;
  private final LocationProfiles locations;
  private final Mailer mailer;

  /**
   * Creates the mailer.
   *
   * @param disputes reads the dispute
   * @param owners the restaurant's owners
   * @param locations the restaurant's locations
   * @param mailer renders and sends the message
   */
  public DisputeAlertMailer(
      DisputeNotices disputes, OwnerContacts owners, LocationProfiles locations, Mailer mailer) {
    this.disputes = disputes;
    this.owners = owners;
    this.locations = locations;
    this.mailer = mailer;
  }

  /**
   * Sends the email of one task.
   *
   * @param task the dispute and the owner
   */
  public void send(DisputeAlertTask task) {
    Optional<OwnerContact> owner = owners.activeOwner(task.ownerId());
    Optional<DisputeNotice> dispute = disputes.findOpen(task.disputeId());
    if (owner.isEmpty() || dispute.isEmpty()) {
      LOG.info(
          "Skipped the alert for dispute {}: it closed or the owner is gone", task.disputeId());
      return;
    }
    DisputeNotice notice = dispute.get();
    Map<String, Object> variables = new HashMap<>();
    variables.put("name", owner.get().name());
    variables.put("orderNumber", notice.orderNumber());
    variables.put(
        "amount", EmailMoney.format(notice.amount().amount(), notice.amount().currency()));
    variables.put("inquiry", notice.inquiry());
    // An archived location has no profile, but its owner still has to answer.
    Optional<LocationProfile> location = locations.find(notice.locationId());
    location.ifPresent(place -> variables.put("location", place.name()));
    ZoneId zone = location.map(LocationProfile::timeZone).orElse(ZoneOffset.UTC);
    notice
        .evidenceDueBy()
        .ifPresent(due -> variables.put("dueBy", EmailTimes.formatWithYear(due, zone)));
    mailer.send(
        MailMessage.toTeam(
            owner.get().email(),
            "A customer disputed the payment for order %s".formatted(notice.orderNumber()),
            "dispute-opened",
            variables));
  }
}
