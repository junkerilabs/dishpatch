package dev.manish.dishpatch.reservation.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.reservation.domain.BookingRules;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * When a location takes reservations and what it accepts.
 *
 * @param enabled whether guests may book; needs hours and a guest limit
 * @param hours when booked parties are seated, up to 21 stretches a week
 * @param slotMinutes the gap between bookable times: 15, 30 or 60
 * @param stayMinutes how long a party usually stays
 * @param minPartySize the smallest party that may book
 * @param maxPartySize the largest party that may book
 * @param guestLimit the most guests booked at the same time
 * @param minNoticeMinutes how long before its time a booking must be made
 * @param maxDaysAhead how many days ahead guests may book
 * @param bookingEmails whether the location is emailed when a guest books or cancels online; true
 *     when left out
 */
record ReservationSettingsRequest(
    @NotNull Boolean enabled,
    @NotNull @Size(max = 21) List<@NotNull @Valid SeatingHoursBody> hours,
    @NotNull @Schema(description = "15, 30 or 60", example = "30") Integer slotMinutes,
    @NotNull @Min(15) @Max(480) Integer stayMinutes,
    @NotNull @Min(1) @Max(100) Integer minPartySize,
    @NotNull @Min(1) @Max(100) Integer maxPartySize,
    @NotNull @Min(0) @Max(5000) Integer guestLimit,
    @NotNull @Min(0) @Max(20160) Integer minNoticeMinutes,
    @NotNull @Min(0) @Max(365) Integer maxDaysAhead,
    @Schema(description = "Email the location when a guest books or cancels online; on by default")
        Boolean bookingEmails) {

  /** Times fall on a quarter, half or whole hour. */
  @JsonIgnore
  @jakarta.validation.constraints.AssertTrue(
      message = "bookable times must be 15, 30 or 60 minutes apart")
  public boolean isSlotOffered() {
    return slotMinutes == null || BookingRules.SLOT_CHOICES.contains(slotMinutes);
  }

  /** The smallest party is no larger than the largest. */
  @JsonIgnore
  @jakarta.validation.constraints.AssertTrue(
      message = "minPartySize must not be above maxPartySize")
  public boolean isPartyRangeInOrder() {
    return minPartySize == null || maxPartySize == null || minPartySize <= maxPartySize;
  }

  /** Reservations need times to book and room for the largest party. */
  @JsonIgnore
  @jakarta.validation.constraints.AssertTrue(
      message = "turning reservations on needs hours and a guestLimit of maxPartySize")
  public boolean isReadyWhenEnabled() {
    if (enabled == null || !enabled || hours == null) {
      return true;
    }
    return !hours.isEmpty()
        && (guestLimit == null || maxPartySize == null || guestLimit >= maxPartySize);
  }

  boolean sendsBookingEmails() {
    return bookingEmails == null || bookingEmails;
  }

  BookingRules rules() {
    return new BookingRules(
        enabled,
        slotMinutes,
        stayMinutes,
        minPartySize,
        maxPartySize,
        guestLimit,
        minNoticeMinutes,
        maxDaysAhead);
  }
}
