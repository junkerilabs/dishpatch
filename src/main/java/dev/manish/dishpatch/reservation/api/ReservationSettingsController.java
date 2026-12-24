package dev.manish.dishpatch.reservation.api;

import dev.manish.dishpatch.reservation.application.ReservationSettingsService;
import dev.manish.dishpatch.reservation.application.ReservationSettingsService.BlockedTime;
import dev.manish.dishpatch.reservation.application.ReservationSettingsService.Versioned;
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
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * When a location takes reservations, how many guests it seats at once and the times it blocks
 * (KAN-299), for its owner and its managers (BR-007).
 */
@RestController
public class ReservationSettingsController {

  private static final String SETTINGS_PATH =
      "/api/v1/admin/locations/{locationId}/reservation-settings";
  private static final String BLOCKS_PATH =
      "/api/v1/admin/locations/{locationId}/reservation-blocks";

  private static final SortAllowlist BLOCK_SORTS = SortAllowlist.of("startsAt");

  private final ReservationSettingsService reservations;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param reservations reads and changes the settings
   * @param managedLocations the locations a manager manages
   */
  public ReservationSettingsController(
      ReservationSettingsService reservations, ManagedLocations managedLocations) {
    this.reservations = reservations;
    this.managedLocations = managedLocations;
  }

  /**
   * A location's reservation settings.
   *
   * @param locationId the location
   * @param accessToken the signed-in owner or manager
   * @return the settings with their version
   */
  @GetMapping(SETTINGS_PATH)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Read when a location takes reservations and how many guests it seats")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers =
          @Header(
              name = HttpHeaders.ETAG,
              description = "Send it back in If-Match",
              schema = @Schema(type = "string")),
      content = @Content(schema = @Schema(implementation = ReservationSettingsResponse.class)))
  public ResponseEntity<ReservationSettingsResponse> getReservationSettings(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    return respond(reservations.read(staff(accessToken), locationId));
  }

  /**
   * Replaces a location's reservation settings.
   *
   * @param locationId the location
   * @param request the new settings
   * @param ifMatch the version the caller last read
   * @param accessToken the signed-in owner or manager
   * @return the settings with their new version
   */
  @PutMapping(SETTINGS_PATH)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Choose when a location takes reservations and how many guests it seats")
  @IfMatchResponses
  public ResponseEntity<ReservationSettingsResponse> changeReservationSettings(
      @PathVariable UUID locationId,
      @Valid @RequestBody ReservationSettingsRequest request,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    return respond(
        reservations.change(
            staff(accessToken),
            locationId,
            IfMatch.require(ifMatch),
            request.rules(),
            request.hours().stream().map(SeatingHoursBody::toHours).toList()));
  }

  /**
   * Pages the times a location blocks that are not over yet, the next one first.
   *
   * @param locationId the location
   * @param pageable the page number, size and sort
   * @param accessToken the signed-in owner or manager
   * @return one page of blocks
   */
  @GetMapping(BLOCKS_PATH)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Page the coming times a location takes no reservations for")
  public PagedModel<ReservationBlockResponse> listReservationBlocks(
      @PathVariable UUID locationId,
      @ParameterObject @PageableDefault(size = 50, sort = "startsAt") Pageable pageable,
      @AuthenticationPrincipal Jwt accessToken) {
    return new PagedModel<>(
        reservations
            .blocks(staff(accessToken), locationId, BLOCK_SORTS.apply(pageable))
            .map(ReservationBlockResponse::of));
  }

  /**
   * Blocks a date or a time range. Bookings already made for it stay.
   *
   * @param locationId the location
   * @param request the time to block
   * @param accessToken the signed-in owner or manager
   * @return the block
   */
  @PostMapping(BLOCKS_PATH)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      summary = "Take no reservations for a date or a time range",
      description =
          "Times are the location's own. Block a whole date from its midnight to the next one."
              + " Bookings already made for the time stay.")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers =
          @Header(
              name = HttpHeaders.LOCATION,
              description = "The new block",
              schema = @Schema(type = "string")),
      content = @Content(schema = @Schema(implementation = ReservationBlockResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The time ends before it starts, or is over",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<ReservationBlockResponse> addReservationBlock(
      @PathVariable UUID locationId,
      @Valid @RequestBody ReservationBlockRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    BlockedTime block =
        reservations.block(
            staff(accessToken), locationId, request.from(), request.to(), request.reason());
    return ResponseEntity.created(
            URI.create(
                "/api/v1/admin/locations/%s/reservation-blocks/%s"
                    .formatted(locationId, block.id())))
        .body(ReservationBlockResponse.of(block));
  }

  /**
   * Removes a block, so its time can be booked again.
   *
   * @param locationId the location
   * @param blockId the block
   * @param accessToken the signed-in owner or manager
   */
  @DeleteMapping(BLOCKS_PATH + "/{blockId}")
  @PreAuthorize("hasRole('MANAGER')")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(summary = "Take reservations for a blocked time again")
  public void removeReservationBlock(
      @PathVariable UUID locationId,
      @PathVariable UUID blockId,
      @AuthenticationPrincipal Jwt accessToken) {
    reservations.unblock(staff(accessToken), locationId, blockId);
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  private static ResponseEntity<ReservationSettingsResponse> respond(Versioned settings) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(settings.version()).formattedTag())
        .body(ReservationSettingsResponse.of(settings));
  }
}
