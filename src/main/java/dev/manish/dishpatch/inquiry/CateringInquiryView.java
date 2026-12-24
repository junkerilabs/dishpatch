package dev.manish.dishpatch.inquiry;

import java.time.Instant;
import java.util.UUID;

/**
 * A catering inquiry as other modules read it, such as the emails about it.
 *
 * @param id the inquiry
 * @param locationId the location asked
 * @param status how far staff got with it
 * @param receivedAt when it was sent
 * @param event what is asked for
 * @param contact who asked
 */
public record CateringInquiryView(
    UUID id,
    UUID locationId,
    InquiryStatus status,
    Instant receivedAt,
    Event event,
    Contact contact) {

  /**
   * The event a guest asks about.
   *
   * @param at when it is
   * @param guests how many people it is for
   * @param handover whether the food is collected or delivered
   * @param message what the guest wants, in their own words
   */
  public record Event(Instant at, int guests, Handover handover, String message) {

    /** Leaves the message out, which can hold personal data. */
    @Override
    public String toString() {
      return "Event[at=%s, guests=%d, handover=%s]".formatted(at, guests, handover);
    }
  }

  /**
   * Who to get back to.
   *
   * @param name the guest's name
   * @param email the guest's email
   * @param phone the guest's phone, in E.164 form
   */
  public record Contact(String name, String email, String phone) {

    /** Leaves the contact details out, which are personal data. */
    @Override
    public String toString() {
      return "Contact[]";
    }
  }
}
