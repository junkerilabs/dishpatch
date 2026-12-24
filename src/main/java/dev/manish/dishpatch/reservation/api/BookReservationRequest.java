package dev.manish.dishpatch.reservation.api;

import dev.manish.dishpatch.reservation.application.GuestReservations.Booking;
import dev.manish.dishpatch.shared.validation.Phone;
import dev.manish.dishpatch.shared.validation.PlainText;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A booking to make.
 *
 * @param startsAt one of the times offered
 * @param partySize how many guests are coming
 * @param name the guest's name
 * @param email where the confirmation goes
 * @param phone the guest's phone, in E.164 form
 * @param note what the restaurant should know, such as a high chair; may be left out
 */
record BookReservationRequest(
    @NotNull Instant startsAt,
    @NotNull @Min(1) @Max(1000) Integer partySize,
    @NotBlank @Size(max = 100) @Pattern(regexp = PlainText.ONE_LINE) String name,
    @NotBlank @Email @Size(max = 254) String email,
    @NotBlank @Phone String phone,
    @Size(max = 500) @Pattern(regexp = PlainText.LINES) String note) {

  Booking toBooking(UUID locationId) {
    return new Booking(
        locationId, startsAt, partySize, name, email, phone, Objects.requireNonNullElse(note, ""));
  }

  /** Leaves the contact details out, which are personal data. */
  @Override
  public String toString() {
    return "BookReservationRequest[startsAt=%s, partySize=%d]".formatted(startsAt, partySize);
  }
}
