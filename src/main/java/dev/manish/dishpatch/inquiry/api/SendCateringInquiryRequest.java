package dev.manish.dishpatch.inquiry.api;

import dev.manish.dishpatch.inquiry.CateringInquiryView.Contact;
import dev.manish.dishpatch.inquiry.Handover;
import dev.manish.dishpatch.inquiry.application.CateringInquiryService.Request;
import dev.manish.dishpatch.shared.validation.Phone;
import dev.manish.dishpatch.shared.validation.PlainText;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;

/**
 * A request to cater an event.
 *
 * @param name the guest's name
 * @param email the guest's email, which gets a confirmation
 * @param phone the guest's phone, in E.164 form
 * @param time when the event is, on the location's clock
 * @param guests how many people it is for
 * @param handover whether the food is collected or delivered
 * @param message what the guest wants
 */
record SendCateringInquiryRequest(
    @NotBlank @Size(max = 100) @Pattern(regexp = PlainText.ONE_LINE) String name,
    @NotBlank @Email @Size(max = 254) String email,
    @NotBlank @Phone String phone,
    @NotNull @Schema(type = "string", example = "2027-06-12T12:00:00") LocalDateTime time,
    @NotNull @Min(1) @Max(100000) Integer guests,
    @NotNull Handover handover,
    @NotBlank @Size(max = 2000) @Pattern(regexp = PlainText.LINES) String message) {

  Request request() {
    return new Request(time, guests, handover, message);
  }

  Contact contact() {
    return new Contact(name, email, phone);
  }

  /** Leaves the contact details and the message out, which are personal data. */
  @Override
  public String toString() {
    return "SendCateringInquiryRequest[time=%s, guests=%d]".formatted(time, guests);
  }
}
