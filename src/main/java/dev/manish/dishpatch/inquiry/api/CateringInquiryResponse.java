package dev.manish.dishpatch.inquiry.api;

import dev.manish.dishpatch.inquiry.CateringInquiryView;
import dev.manish.dishpatch.inquiry.CateringInquiryView.Contact;
import dev.manish.dishpatch.inquiry.CateringInquiryView.Event;
import dev.manish.dishpatch.inquiry.Handover;
import dev.manish.dishpatch.inquiry.InquiryStatus;
import dev.manish.dishpatch.inquiry.application.CateringInquiryService.Entry;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A catering inquiry as staff see it.
 *
 * @param id the inquiry
 * @param status how far staff got with it
 * @param receivedAt when it was sent
 * @param time when the event is, on the location's clock
 * @param timeZone the location's IANA zone
 * @param guests how many people it is for
 * @param handover whether the food is collected or delivered
 * @param message what the guest wants, in their own words
 * @param name the guest's name
 * @param email the guest's email
 * @param phone the guest's phone
 */
record CateringInquiryResponse(
    UUID id,
    InquiryStatus status,
    Instant receivedAt,
    @Schema(type = "string", example = "2027-06-12T12:00:00") LocalDateTime time,
    String timeZone,
    int guests,
    Handover handover,
    String message,
    String name,
    String email,
    String phone) {

  static CateringInquiryResponse of(Entry entry) {
    CateringInquiryView inquiry = entry.inquiry();
    Event event = inquiry.event();
    Contact contact = inquiry.contact();
    return new CateringInquiryResponse(
        inquiry.id(),
        inquiry.status(),
        inquiry.receivedAt(),
        LocalDateTime.ofInstant(event.at(), entry.zone()),
        entry.zone().getId(),
        event.guests(),
        event.handover(),
        event.message(),
        contact.name(),
        contact.email(),
        contact.phone());
  }
}
