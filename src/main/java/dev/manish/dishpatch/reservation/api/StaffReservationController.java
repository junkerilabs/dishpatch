package dev.manish.dishpatch.reservation.api;

import dev.manish.dishpatch.reservation.application.StaffReservations;
import dev.manish.dishpatch.reservation.application.StaffReservations.Entry;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.time.LocalDate;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Staff see who is coming to their location, take bookings by phone and keep them right (KAN-305).
 * Staff and managers act at the locations they work at, owners at every one (BR-007).
 */
@RestController
@PreAuthorize("hasRole('STAFF')")
public class StaffReservationController {

  private static final String LOCATION = "/api/v1/locations/{locationId}";
  private static final String RESERVATIONS = LOCATION + "/reservations";
  private static final String RESERVATION = RESERVATIONS + "/{reservationId}";

  private static final SortAllowlist SORTS = SortAllowlist.of("startsAt");

  private final StaffReservations reservations;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param reservations reads and changes the bookings
   * @param managedLocations the locations each staff member works at
   */
  public StaffReservationController(
      StaffReservations reservations, ManagedLocations managedLocations) {
    this.reservations = reservations;
    this.managedLocations = managedLocations;
  }

  /**
   * Pages the reservations that start on a date, the earliest first.
   *
   * @param locationId the location
   * @param date the date on the location's calendar
   * @param pageable the page number, size and sort
   * @param accessToken the signed-in staff member
   * @return one page of reservations, whatever their status
   */
  @GetMapping(RESERVATIONS)
  @Operation(summary = "Page a location's reservations on a date")
  @ApiResponse(responseCode = "200", description = "OK", useReturnTypeSchema = true)
  public ResponseEntity<PagedModel<StaffReservationResponse>> listReservations(
      @PathVariable UUID locationId,
      @RequestParam LocalDate date,
      @ParameterObject @PageableDefault(size = 50, sort = "startsAt") Pageable pageable,
      @AuthenticationPrincipal Jwt accessToken) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(
            new PagedModel<>(
                reservations
                    .on(staff(accessToken), locationId, date, SORTS.apply(pageable))
                    .map(StaffReservationResponse::of)));
  }

  /**
   * Reads one reservation, with the version that a change sends back.
   *
   * @param locationId the location
   * @param reservationId the reservation
   * @param accessToken the signed-in staff member
   * @return the reservation
   */
  @GetMapping(RESERVATION)
  @Operation(summary = "Read a location's reservation")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers =
          @Header(
              name = HttpHeaders.ETAG,
              description = "Send it back in If-Match",
              schema = @Schema(type = "string")),
      content = @Content(schema = @Schema(implementation = StaffReservationResponse.class)))
  public ResponseEntity<StaffReservationResponse> getReservation(
      @PathVariable UUID locationId,
      @PathVariable UUID reservationId,
      @AuthenticationPrincipal Jwt accessToken) {
    return respond(
        ResponseEntity.ok(), reservations.read(staff(accessToken), locationId, reservationId));
  }

  /**
   * Adds a booking taken by phone or in person.
   *
   * @param locationId the location
   * @param request the booking
   * @param accessToken the signed-in staff member
   * @return the booking
   */
  @PostMapping(LOCATION + "/phone-reservations")
  @Operation(
      summary = "Add a reservation taken by phone or in person",
      description =
          "Seating hours, blocked times and party sizes bind online bookings only. Going over the"
              + " guest limit answers 409 GUEST_LIMIT_EXCEEDED; send allowOverLimit to go ahead.")
  @ApiResponse(
      responseCode = "201",
      description = "Booked",
      headers = {
        @Header(
            name = HttpHeaders.LOCATION,
            description = "The reservation",
            schema = @Schema(type = "string")),
        @Header(
            name = HttpHeaders.ETAG,
            description = "Send it back in If-Match",
            schema = @Schema(type = "string"))
      },
      content = @Content(schema = @Schema(implementation = StaffReservationResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "Over the guest limit",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The time is over or more than a year away",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<StaffReservationResponse> addPhoneReservation(
      @PathVariable UUID locationId,
      @Valid @RequestBody AddReservationRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    Entry added =
        reservations.add(staff(accessToken), locationId, request.wanted(), request.guest());
    URI location =
        URI.create(
            "/api/v1/locations/%s/reservations/%s".formatted(locationId, added.reservation().id()));
    return respond(ResponseEntity.created(location), added);
  }

  /**
   * Changes when a booked party comes or how many. The guest gets an email.
   *
   * @param locationId the location
   * @param reservationId the reservation
   * @param ifMatch the version the caller last read
   * @param request the new time and party size
   * @param accessToken the signed-in staff member
   * @return the reservation with its new version
   */
  @PutMapping(RESERVATION)
  @Operation(summary = "Change a reservation's time or party size, and tell the guest")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "409",
      description = "Over the guest limit",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The time is not accepted, or the party is no longer just expected",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<StaffReservationResponse> changeReservation(
      @PathVariable UUID locationId,
      @PathVariable UUID reservationId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody ChangeReservationRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    return respond(
        ResponseEntity.ok(),
        reservations.change(
            staff(accessToken),
            locationId,
            reservationId,
            IfMatch.require(ifMatch),
            request.wanted()));
  }

  /**
   * Marks a party seated, completed or a no-show, or cancels it, which emails the guest.
   *
   * @param locationId the location
   * @param reservationId the reservation
   * @param ifMatch the version the caller last read
   * @param request the status asked for
   * @param accessToken the signed-in staff member
   * @return the reservation with its new version
   */
  @PatchMapping(RESERVATION + "/status")
  @Operation(
      summary = "Seat a party, mark it completed or a no-show, or cancel its reservation",
      description =
          "BOOKED can become SEATED, NO_SHOW or CANCELLED; SEATED can become COMPLETED. Every step"
              + " but a cancellation can be taken back. CANCELLED, NO_SHOW and COMPLETED free the"
              + " party's seats.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "409",
      description = "Taking the seats back would go over the guest limit",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The reservation cannot move to that status",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<StaffReservationResponse> changeReservationStatus(
      @PathVariable UUID locationId,
      @PathVariable UUID reservationId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody ReservationStatusRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    return respond(
        ResponseEntity.ok(),
        reservations.move(
            staff(accessToken),
            locationId,
            reservationId,
            IfMatch.require(ifMatch),
            request.status(),
            Boolean.TRUE.equals(request.allowOverLimit())));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  private static ResponseEntity<StaffReservationResponse> respond(
      ResponseEntity.BodyBuilder response, Entry entry) {
    return response
        .eTag(IfMatch.etag(entry.version()).formattedTag())
        .cacheControl(CacheControl.noStore())
        .body(StaffReservationResponse.of(entry));
  }
}
