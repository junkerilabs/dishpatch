package dev.manish.dishpatch.reservation.api;

import dev.manish.dishpatch.reservation.ReservationView.Guest;
import dev.manish.dishpatch.reservation.application.StaffReservations.Wanted;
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
import java.util.Objects;
import java.util.Optional;

/**
 * A booking staff take by phone or in person.
 *
 * @param time when the party comes, on the location's clock
 * @param partySize how many guests are coming
 * @param allowOverLimit true to go over the guest limit after the warning
 * @param name the guest's name
 * @param phone the guest's phone, in E.164 form
 * @param email where to send the confirmation and reminder; without one the guest gets no emails
 * @param note what the restaurant should know; may be left out
 */
record AddReservationRequest(
    @NotNull @Schema(type = "string", example = "2027-03-12T18:30:00") LocalDateTime time,
    @NotNull @Min(1) @Max(1000) Integer partySize,
    Boolean allowOverLimit,
    @NotBlank @Size(max = 100) @Pattern(regexp = PlainText.ONE_LINE) String name,
    @NotBlank @Phone String phone,
    @Email @Size(min = 3, max = 254) String email,
    @Size(max = 500) @Pattern(regexp = PlainText.LINES) String note) {

  Wanted wanted() {
    return new Wanted(time, partySize, Boolean.TRUE.equals(allowOverLimit));
  }

  Guest guest() {
    return new Guest(name, Optional.ofNullable(email), phone, Objects.requireNonNullElse(note, ""));
  }

  /** Leaves the contact details out, which are personal data. */
  @Override
  public String toString() {
    return "AddReservationRequest[time=%s, partySize=%d]".formatted(time, partySize);
  }
}
