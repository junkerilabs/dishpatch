package dev.manish.dishpatch.reservation.api;

import dev.manish.dishpatch.reservation.application.GuestReservations;
import dev.manish.dishpatch.reservation.application.GuestReservations.Booked;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.security.RequiresTurnstile;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Guests book a table by party size without an account, and see or cancel the booking by the
 * private link in their confirmation (KAN-303). A link that opens nothing reads as 404, and no
 * cache keeps an answer with contact details.
 */
@RestController
public class GuestReservationController {

  private static final String LOCATION = "/api/v1/locations/{locationId}";
  private static final String LINK = "/api/v1/reservations/links/{token}";

  private final GuestReservations reservations;

  /**
   * Creates the controller.
   *
   * @param reservations finds times and keeps the bookings
   */
  public GuestReservationController(GuestReservations reservations) {
    this.reservations = reservations;
  }

  /**
   * What a location books online, for the booking form.
   *
   * @param locationId the location
   * @return whether it takes reservations, for which parties and until when
   */
  @GetMapping(LOCATION + "/reservation-options")
  @PermitAll
  @Operation(summary = "Read whether a location takes reservations, and for which parties")
  public ReservationOptionsResponse getReservationOptions(@PathVariable UUID locationId) {
    return ReservationOptionsResponse.of(reservations.options(locationId));
  }

  /**
   * The times a party can book on a date.
   *
   * @param locationId the location
   * @param date the date, in the location's time zone
   * @param partySize how many guests are coming
   * @return the times
   */
  @GetMapping(LOCATION + "/reservation-times")
  @PermitAll
  @Operation(summary = "Find the times a party can book on a date")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "422",
      description =
          "The location takes no online reservations, not for a party of this size, or the guest"
              + " already has the most coming reservations one email or phone may hold",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ReservationTimesResponse listReservationTimes(
      @PathVariable UUID locationId,
      @RequestParam LocalDate date,
      @RequestParam @Min(1) @Max(1000) int partySize) {
    return ReservationTimesResponse.of(
        date, partySize, reservations.times(locationId, date, partySize));
  }

  /**
   * Books a time. A signed-in customer's booking is linked to their account.
   *
   * @param locationId the location
   * @param idempotencyKey the client's key for this request
   * @param request what to book
   * @param accessToken the signed-in customer, or none for a guest
   * @return the confirmed booking, the first time with 201 and on a retry with the same answer
   */
  @PostMapping(LOCATION + "/reservations")
  @PreAuthorize("isAnonymous() or hasRole('CUSTOMER')")
  @Operation(summary = "Book a table for a party, as a customer or a guest")
  @ApiResponse(
      responseCode = "201",
      description = "Booked",
      headers =
          @Header(
              name = IdempotentResponse.REPLAYED_HEADER,
              description = "true on a retry",
              schema = @Schema(type = "string")),
      content = @Content(schema = @Schema(implementation = BookedReservationResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The time is not offered or its last seats were just taken",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The location takes no online reservations, or not for a party of this size",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  @RequiresTurnstile(action = "reservation")
  public ResponseEntity<BookedReservationResponse> bookReservation(
      @PathVariable UUID locationId,
      @RequestHeader(name = IdempotentRequest.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody BookReservationRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    Optional<UUID> customerId =
        Optional.ofNullable(accessToken).map(token -> UUID.fromString(token.getSubject()));
    Booked booked = reservations.book(request.toBooking(locationId), customerId, idempotencyKey);
    ResponseEntity.BodyBuilder response =
        ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore());
    if (booked.replayed()) {
      response.header(IdempotentResponse.REPLAYED_HEADER, "true");
    }
    return response.body(
        new BookedReservationResponse(
            GuestReservationResponse.of(booked.detail()), booked.linkToken()));
  }

  /**
   * Opens a booking by its private link.
   *
   * @param token the token from the link
   * @return the booking
   */
  @GetMapping(LINK)
  @PermitAll
  @Operation(summary = "Open a reservation by the private link in its confirmation email")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = GuestReservationResponse.class)))
  @RateLimitedResponse
  public ResponseEntity<GuestReservationResponse> getReservationByLink(
      @PathVariable @Size(max = 100) String token) {
    return privately(GuestReservationResponse.of(reservations.byLink(token)));
  }

  /**
   * Cancels a booking by its private link.
   *
   * @param token the token from the link
   * @return the booking, now cancelled
   */
  @PostMapping(LINK + "/cancellation")
  @PermitAll
  @Operation(summary = "Cancel a reservation by its private link")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = GuestReservationResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The party's time has come, so only the restaurant can cancel",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<GuestReservationResponse> cancelReservationByLink(
      @PathVariable @Size(max = 100) String token) {
    return privately(GuestReservationResponse.of(reservations.cancelByLink(token)));
  }

  private static ResponseEntity<GuestReservationResponse> privately(
      GuestReservationResponse reservation) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reservation);
  }
}
