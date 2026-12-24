package dev.manish.dishpatch.inquiry.api;

import dev.manish.dishpatch.inquiry.ContactMessageView.Sender;
import dev.manish.dishpatch.inquiry.ContactSubject;
import dev.manish.dishpatch.shared.validation.Phone;
import dev.manish.dishpatch.shared.validation.PlainText;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * A message to a location.
 *
 * @param name the guest's name
 * @param email the guest's email, which gets a confirmation
 * @param phone the guest's phone in E.164 form, when they want a call
 * @param subject what the message is about
 * @param message the guest's words
 */
record SendContactMessageRequest(
    @NotBlank @Size(max = 100) @Pattern(regexp = PlainText.ONE_LINE) String name,
    @NotBlank @Email @Size(max = 254) String email,
    @Phone String phone,
    @NotNull ContactSubject subject,
    @NotBlank @Size(max = 2000) @Pattern(regexp = PlainText.LINES) String message) {

  /** Trims first, so that a name or message of nothing but spaces of any kind is refused. */
  SendContactMessageRequest {
    name = name == null ? null : name.strip();
    message = message == null ? null : message.strip();
  }

  Sender sender() {
    return new Sender(name, email, phone);
  }

  /** Leaves the contact details and the message out, which are personal data. */
  @Override
  public String toString() {
    return "SendContactMessageRequest[subject=%s]".formatted(subject);
  }
}
