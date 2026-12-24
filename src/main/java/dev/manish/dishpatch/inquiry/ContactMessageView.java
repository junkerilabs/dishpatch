package dev.manish.dishpatch.inquiry;

import java.time.Instant;
import java.util.UUID;

/**
 * A guest's message as staff and the emails about it read it.
 *
 * @param id the message
 * @param locationId the location it was sent to
 * @param receivedAt when it was sent
 * @param subject what it is about
 * @param message the guest's words
 * @param sender who sent it
 */
public record ContactMessageView(
    UUID id,
    UUID locationId,
    Instant receivedAt,
    ContactSubject subject,
    String message,
    Sender sender) {

  /** Leaves the guest's words out, which can hold personal data. */
  @Override
  public String toString() {
    return "ContactMessageView[id=%s, subject=%s]".formatted(id, subject);
  }

  /**
   * Who to reply to.
   *
   * @param name the guest's name
   * @param email the guest's email
   * @param phone the guest's phone in E.164 form, or {@code null} when they gave none
   */
  public record Sender(String name, String email, String phone) {

    /** Leaves the contact details out, which are personal data. */
    @Override
    public String toString() {
      return "Sender[]";
    }
  }
}
