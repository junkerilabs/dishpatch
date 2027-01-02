package dev.manish.dishpatch.notification;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Sends a restaurant's offers by email (KAN-515), only to guests who agreed to them, each with the
 * restaurant's postal address and a link that stops them, as the FTC's CAN-SPAM guide asks.
 */
public interface OfferEmails {

  /**
   * Whether an offer may go to an address now.
   *
   * @param to the address, in any case
   * @return true while the person there wants offers
   */
  boolean wanted(String to);

  /**
   * Sends an offer, unless the guest doesn't want offers or the location sends its guests no
   * emails. Call it outside a transaction: it waits for the mail server.
   *
   * @param to the guest's address
   * @param offer what the email says
   * @return false when nothing was sent, because the guest or the location doesn't want it
   * @throws org.springframework.mail.MailException when it cannot be sent
   */
  boolean send(String to, Offer offer);

  /**
   * Sends somebody of the restaurant an offer as a guest would get it, whatever the guests want.
   *
   * @param to their address
   * @param offer what the email says
   * @throws org.springframework.mail.MailException when it cannot be sent
   */
  void sendTest(String to, Offer offer);

  /**
   * An offer as a guest would get it, without sending it.
   *
   * @param offer what the email says
   * @return the email
   */
  Preview preview(Offer offer);

  /**
   * How many guests may get the bound restaurant's offers now.
   *
   * @return the count
   */
  long readers();

  /**
   * What an offer email says.
   *
   * @param locationId the location it is from, which gives the address, phone and time zone
   * @param subject the subject line
   * @param message the restaurant's own words; line breaks are kept
   * @param gift what the guest gets, or {@code null} for an email without an offer
   */
  record Offer(UUID locationId, String subject, String message, @Nullable Gift gift) {

    /** Checks the parts that every offer has. */
    public Offer {
      Objects.requireNonNull(locationId, "locationId");
      Objects.requireNonNull(subject, "subject");
      Objects.requireNonNull(message, "message");
    }
  }

  /**
   * What a guest gets.
   *
   * @param title what it is, such as {@code 15% off your next order}
   * @param rule what the order needs, such as the smallest order; empty for nothing
   * @param code the guest's own code
   * @param ends when the code stops working
   */
  record Gift(String title, Optional<String> rule, String code, Instant ends) {}

  /**
   * An email as a mail program shows it.
   *
   * @param from the sender's name
   * @param subject the subject line
   * @param html the HTML part
   * @param text the plain-text part
   */
  record Preview(String from, String subject, String html, String text) {}
}
