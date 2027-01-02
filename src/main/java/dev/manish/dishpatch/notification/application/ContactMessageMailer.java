package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.inquiry.ContactMessageView;
import dev.manish.dishpatch.inquiry.ContactMessages;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * Tells a guest their message arrived, and hands it to the location (KAN-314). The guest's email
 * leaves their message out, for the reason {@link CateringInquiryMailer} gives.
 */
@Service
public class ContactMessageMailer {

  private final ContactMessages messages;
  private final LocationProfiles locations;
  private final OrderEmailSettings settings;
  private final LocationInbox inbox;
  private final RecipientLimit recipients;
  private final Mailer mailer;

  /**
   * Creates the mailer.
   *
   * @param messages reads the message
   * @param locations reads the location's name and phone
   * @param settings the location's reply-to address
   * @param inbox where the location's own notices go
   * @param recipients caps what one guest's address gets
   * @param mailer renders and sends the email
   */
  ContactMessageMailer(
      ContactMessages messages,
      LocationProfiles locations,
      OrderEmailSettings settings,
      LocationInbox inbox,
      RecipientLimit recipients,
      Mailer mailer) {
    this.messages = messages;
    this.locations = locations;
    this.settings = settings;
    this.inbox = inbox;
    this.recipients = recipients;
    this.mailer = mailer;
  }

  /**
   * Sends the email of one task in the bound tenant. Nothing is sent when the message was deleted
   * or the location is gone, and no confirmation to an address that got its share this hour.
   *
   * @param task the message and who is told
   */
  public void send(ContactMessageEmailTask task) {
    messages
        .find(task.messageId())
        .flatMap(message ->
            locations
                .find(message.locationId())
                .flatMap(location ->
                    switch (task.email()) {
                      case GUEST ->
                          Optional.of(confirmation(message, location))
                              .filter(mail -> recipients.take(message.sender().email()));
                      case LOCATION -> notice(message, location);
                    }))
        .ifPresent(mailer::send);
  }

  /** Leaves the sender's name and message out: anyone can type any address into the form. */
  private MailMessage confirmation(ContactMessageView message, LocationProfile at) {
    return MailMessage.toGuest(
        message.sender().email(),
        "%s received your message".formatted(at.name()),
        "contact-message",
        Map.of("locationName", at.name(), "locationPhone", at.phone()),
        settings.forLocation(at.id()).replyTo().orElse(null));
  }

  private Optional<MailMessage> notice(ContactMessageView message, LocationProfile at) {
    Map<String, Object> variables = new LinkedHashMap<>();
    variables.put("name", message.sender().name());
    variables.put("email", message.sender().email());
    if (message.sender().phone() != null) {
      variables.put("phone", message.sender().phone());
    }
    variables.put("locationName", at.name());
    variables.put("subject", message.subject().label());
    variables.put("message", message.message());
    return inbox
        .of(at.id())
        .map(address ->
            MailMessage.toTeam(
                address,
                "New message at %s: %s".formatted(at.name(), message.subject().label()),
                "contact-message-notice",
                variables,
                message.sender().email()));
  }
}
