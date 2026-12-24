package dev.manish.dishpatch.inquiry.api;

import dev.manish.dishpatch.inquiry.ContactMessageView;
import dev.manish.dishpatch.inquiry.ContactMessageView.Sender;
import dev.manish.dishpatch.inquiry.ContactSubject;
import java.time.Instant;
import java.util.UUID;

/**
 * A guest's message as staff see it.
 *
 * @param id the message
 * @param receivedAt when it was sent
 * @param subject what it is about
 * @param message the guest's words
 * @param name the guest's name
 * @param email the guest's email
 * @param phone the guest's phone, left out when they gave none
 */
record ContactMessageResponse(
    UUID id,
    Instant receivedAt,
    ContactSubject subject,
    String message,
    String name,
    String email,
    String phone) {

  static ContactMessageResponse of(ContactMessageView message) {
    Sender sender = message.sender();
    return new ContactMessageResponse(
        message.id(),
        message.receivedAt(),
        message.subject(),
        message.message(),
        sender.name(),
        sender.email(),
        sender.phone());
  }

  /** Leaves the contact details and the message out, which are personal data. */
  @Override
  public String toString() {
    return "ContactMessageResponse[id=%s, subject=%s]".formatted(id, subject);
  }
}
