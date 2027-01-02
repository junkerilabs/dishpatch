package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.inquiry.CateringInquiries;
import dev.manish.dishpatch.inquiry.CateringInquiryView;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.notification.domain.InquiryEmail;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * Tells a guest their catering inquiry arrived, and hands it to the location (KAN-300). The guest's
 * email leaves their message out: anyone can type another person's address, and the restaurant
 * should not send strangers a text of the sender's choosing.
 */
@Service
public class CateringInquiryMailer {

  private final CateringInquiries inquiries;
  private final LocationProfiles locations;
  private final OrderEmailSettings settings;
  private final LocationInbox inbox;
  private final RecipientLimit recipients;
  private final Mailer mailer;

  /**
   * Creates the mailer.
   *
   * @param inquiries reads the inquiry
   * @param locations reads the location's name, phone and time zone
   * @param settings the location's reply-to address
   * @param inbox where the location's own notices go
   * @param recipients caps what one guest's address gets
   * @param mailer renders and sends the email
   */
  CateringInquiryMailer(
      CateringInquiries inquiries,
      LocationProfiles locations,
      OrderEmailSettings settings,
      LocationInbox inbox,
      RecipientLimit recipients,
      Mailer mailer) {
    this.inquiries = inquiries;
    this.locations = locations;
    this.settings = settings;
    this.inbox = inbox;
    this.recipients = recipients;
    this.mailer = mailer;
  }

  /**
   * Sends the email of one task in the bound tenant. Nothing is sent when the location is gone, and
   * no confirmation to an address that got its share this hour.
   *
   * @param task the inquiry and who is told
   */
  public void send(CateringInquiryEmailTask task) {
    inquiries
        .find(task.inquiryId())
        .flatMap(inquiry ->
            locations
                .find(inquiry.locationId())
                .flatMap(location -> message(task.email(), inquiry, location)))
        .ifPresent(mailer::send);
  }

  private Optional<MailMessage> message(
      InquiryEmail email, CateringInquiryView inquiry, LocationProfile at) {
    Map<String, Object> variables = new LinkedHashMap<>();
    variables.put("locationName", at.name());
    variables.put("time", EmailTimes.formatWithYear(inquiry.event().at(), at.timeZone()));
    variables.put("guests", inquiry.event().guests());
    variables.put("handover", inquiry.event().handover().name());
    return switch (email) {
      case GUEST -> {
        variables.put("locationPhone", at.phone());
        yield Optional.of(
                MailMessage.toGuest(
                    inquiry.contact().email(),
                    "%s received your catering request".formatted(at.name()),
                    "catering-inquiry",
                    variables,
                    settings.forLocation(at.id()).replyTo().orElse(null)))
            .filter(mail -> recipients.take(inquiry.contact().email()));
      }
      case LOCATION -> {
        variables.put("name", inquiry.contact().name());
        variables.put("email", inquiry.contact().email());
        variables.put("phone", inquiry.contact().phone());
        variables.put("message", inquiry.event().message());
        yield inbox
            .of(at.id())
            .map(address ->
                MailMessage.toTeam(
                    address,
                    "New catering request at %s".formatted(at.name()),
                    "catering-inquiry-notice",
                    variables,
                    inquiry.contact().email()));
      }
    };
  }
}
