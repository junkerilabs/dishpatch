package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.api.LocationRequests.ClosureRequest;
import dev.manish.dishpatch.location.api.LocationRequests.CreateLocationRequest;
import dev.manish.dishpatch.location.api.LocationRequests.SpecialHoursRequest;
import dev.manish.dishpatch.location.api.LocationRequests.StaffDiscountLimitRequest;
import dev.manish.dishpatch.location.api.LocationRequests.TakeOffApproval;
import dev.manish.dishpatch.location.api.LocationRequests.UpdateLocationRequest;
import dev.manish.dishpatch.location.api.LocationRequests.WeeklyHoursRequest;
import dev.manish.dishpatch.location.api.LocationRequests.WindowRequest;
import dev.manish.dishpatch.location.application.AdminLocation;
import dev.manish.dishpatch.location.application.LocationManagement;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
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
import org.springframework.http.HttpHeaders;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Staff endpoints for the restaurant's locations. Owners open and archive locations; owners and
 * managers read and change them, managers only at the locations they work at (BR-007). Changes need
 * the {@code ETag} from the last read in {@code If-Match}.
 */
@RestController
@RequestMapping("/api/v1/admin/locations")
public class LocationManagementController {

  private static final SortAllowlist SORTABLE = SortAllowlist.of("name");

  private final LocationManagement locations;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param locations the staff location use cases
   * @param managedLocations reads the locations a manager works at
   */
  public LocationManagementController(
      LocationManagement locations, ManagedLocations managedLocations) {
    this.locations = locations;
    this.managedLocations = managedLocations;
  }

  /**
   * Lists the restaurant's locations, archived ones left out: every location for an owner, the ones
   * they work at for a manager.
   *
   * @param pageable the page; only {@code name} may be sorted on
   * @param accessToken the caller's access token
   * @return a page of locations
   */
  @GetMapping
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      operationId = "listAdminLocations",
      summary = "List the restaurant's locations for staff")
  @ApiResponse(responseCode = "200", description = "OK")
  public PagedModel<AdminLocationResponse> list(
      @ParameterObject @PageableDefault(size = 50, sort = "name") Pageable pageable,
      @AuthenticationPrincipal Jwt accessToken) {
    return new PagedModel<>(
        locations
            .list(StaffMember.signedIn(accessToken, managedLocations), SORTABLE.apply(pageable))
            .map(AdminLocationResponse::of));
  }

  /**
   * Opens a location. It takes orders once its hours are set.
   *
   * @param request the first details
   * @return the new location, with its {@code Location} and {@code ETag}
   */
  @PostMapping
  @PreAuthorize("hasRole('OWNER')")
  @Operation(operationId = "createLocation", summary = "Open a location")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = {
        @Header(name = HttpHeaders.LOCATION, description = "The new location"),
        @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match")
      },
      content = @Content(schema = @Schema(implementation = AdminLocationResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The slug is already used",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<AdminLocationResponse> create(
      @Valid @RequestBody CreateLocationRequest request) {
    AdminLocation created = locations.create(request.toNewLocation());
    return ResponseEntity.created(URI.create("/api/v1/admin/locations/%s".formatted(created.id())))
        .eTag(IfMatch.etag(created.version()).formattedTag())
        .body(AdminLocationResponse.of(created));
  }

  /**
   * Reads a location with its {@code ETag}.
   *
   * @param locationId the location id
   * @param accessToken the caller's access token
   * @return the location
   */
  @GetMapping("/{locationId}")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "getAdminLocation", summary = "Read a location for staff")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = AdminLocationResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such location, or it is archived",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<AdminLocationResponse> get(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    return respond(locations.get(locationId));
  }

  /**
   * Replaces a location's editable details.
   *
   * @param locationId the location id
   * @param ifMatch the {@code ETag} from the last read
   * @param request the new details
   * @param accessToken the caller's access token
   * @return the changed location with its new {@code ETag}
   */
  @PutMapping("/{locationId}")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "updateLocation", summary = "Change a location")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The new version"),
      content = @Content(schema = @Schema(implementation = AdminLocationResponse.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The location changed since the If-Match version was read",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "428",
      description = "The If-Match header is missing",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<AdminLocationResponse> update(
      @PathVariable UUID locationId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody UpdateLocationRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    staff.requireWorksAt(locationId);
    return respond(
        locations.update(
            locationId, IfMatch.require(ifMatch), request.toDetails(), staff.everyLocation()));
  }

  /**
   * Replaces the whole week of opening hours.
   *
   * @param locationId the location id
   * @param ifMatch the {@code ETag} from the last read
   * @param request the new week
   * @param accessToken the caller's access token
   * @return the changed location with its new {@code ETag}
   */
  @PutMapping("/{locationId}/hours")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "replaceLocationHours", summary = "Replace a location's weekly hours")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The new version"),
      content = @Content(schema = @Schema(implementation = AdminLocationResponse.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The location changed since the If-Match version was read",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "428",
      description = "The If-Match header is missing",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<AdminLocationResponse> replaceHours(
      @PathVariable UUID locationId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody WeeklyHoursRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    return respond(
        locations.replaceWeeklyHours(
            locationId,
            IfMatch.require(ifMatch),
            request.windows().stream().map(WindowRequest::toWindow).toList()));
  }

  /**
   * Sets the hours for one date, such as a holiday closure.
   *
   * @param locationId the location id
   * @param date the local date
   * @param request the times, or none to close all day
   * @param accessToken the caller's access token
   * @return an empty 204
   */
  @PutMapping("/{locationId}/special-hours/{date}")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "setSpecialHours", summary = "Set a location's hours for one date")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> setSpecialHours(
      @PathVariable UUID locationId,
      @PathVariable LocalDate date,
      @Valid @RequestBody SpecialHoursRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    OpeningWindow window =
        request.opensAt() == null
            ? null
            : new OpeningWindow(date.getDayOfWeek(), request.opensAt(), request.closesAt());
    locations.setSpecialHours(locationId, date, window, request.note());
    return ResponseEntity.noContent().build();
  }

  /**
   * Removes the hours for one date, so the weekly hours apply again.
   *
   * @param locationId the location id
   * @param date the local date
   * @param accessToken the caller's access token
   * @return an empty 204
   */
  @DeleteMapping("/{locationId}/special-hours/{date}")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "removeSpecialHours", summary = "Remove a location's hours for one date")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> removeSpecialHours(
      @PathVariable UUID locationId,
      @PathVariable LocalDate date,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    locations.removeSpecialHours(locationId, date);
    return ResponseEntity.noContent().build();
  }

  /**
   * Closes a location early, such as for the rest of the day. It reopens by itself at the given
   * time; the storefront shows it closed until then.
   *
   * @param locationId the location id
   * @param request when it reopens, or nothing for the end of the location's day
   * @param accessToken the caller's access token
   * @return the location with its new {@code ETag}
   */
  @PostMapping("/{locationId}/closure")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "closeLocationEarly", summary = "Close a location early")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The new version"),
      content = @Content(schema = @Schema(implementation = AdminLocationResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The closure does not end within the next week",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<AdminLocationResponse> closeEarly(
      @PathVariable UUID locationId,
      @Valid @RequestBody ClosureRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    return respond(locations.closeEarly(locationId, request.until()));
  }

  /**
   * Ends an early closure now.
   *
   * @param locationId the location id
   * @param accessToken the caller's access token
   * @return the location with its new {@code ETag}
   */
  @DeleteMapping("/{locationId}/closure")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "reopenLocation", summary = "End a location's early closure")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The new version"),
      content = @Content(schema = @Schema(implementation = AdminLocationResponse.class)))
  public ResponseEntity<AdminLocationResponse> reopen(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    return respond(locations.reopen(locationId));
  }

  /**
   * Changes how much staff may take off an order without a manager (KAN-376).
   *
   * @param locationId the location id
   * @param request the percent
   * @return the location with its new {@code ETag}
   */
  @PutMapping("/{locationId}/staff-discount-limit")
  @PreAuthorize("hasRole('OWNER')")
  @Operation(
      operationId = "limitStaffDiscounts",
      summary = "Change how much staff may take off an order without a manager",
      description = "Starts at 0, when every staff discount needs a manager's approval.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The new version"),
      content = @Content(schema = @Schema(implementation = AdminLocationResponse.class)))
  public ResponseEntity<AdminLocationResponse> limitStaffDiscounts(
      @PathVariable UUID locationId, @Valid @RequestBody StaffDiscountLimitRequest request) {
    return respond(locations.limitStaffDiscounts(locationId, request.percent()));
  }

  /**
   * Says whether staff need a manager to take a dish off once the kitchen has it (KAN-508).
   *
   * @param locationId the location id
   * @return whether they do
   */
  @GetMapping("/{locationId}/take-off-approval")
  @PreAuthorize("hasRole('OWNER')")
  @Operation(
      operationId = "getTakeOffApproval",
      summary = "Read whether staff need a manager to take a dish off a sent order")
  public TakeOffApproval getTakeOffApproval(@PathVariable UUID locationId) {
    return new TakeOffApproval(locations.asksManagerToTakeOff(locationId));
  }

  /**
   * Changes whether staff need a manager to take a dish off once the kitchen has it.
   *
   * @param locationId the location id
   * @param request whether they do
   * @return the same, as it is kept
   */
  @PutMapping("/{locationId}/take-off-approval")
  @PreAuthorize("hasRole('OWNER')")
  @Operation(
      operationId = "setTakeOffApproval",
      summary = "Change whether staff need a manager to take a dish off a sent order",
      description =
          "Starts on. A dish that the kitchen does not have yet comes off without one. Why a dish"
              + " came off is asked either way.")
  public TakeOffApproval setTakeOffApproval(
      @PathVariable UUID locationId, @Valid @RequestBody TakeOffApproval request) {
    return new TakeOffApproval(locations.askManagerToTakeOff(locationId, request.needed()));
  }

  /**
   * Archives a location: it leaves the storefront and every list, and its slug stays taken.
   *
   * @param locationId the location id
   * @param ifMatch the {@code ETag} from the last read
   * @return an empty 204
   */
  @DeleteMapping("/{locationId}")
  @PreAuthorize("hasRole('OWNER')")
  @Operation(operationId = "archiveLocation", summary = "Archive a location")
  @ApiResponse(responseCode = "204", description = "No Content")
  @ApiResponse(
      responseCode = "412",
      description = "The location changed since the If-Match version was read",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "428",
      description = "The If-Match header is missing",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> archive(
      @PathVariable UUID locationId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    locations.archive(locationId, IfMatch.require(ifMatch));
    return ResponseEntity.noContent().build();
  }

  /** Managers act only at their own locations (BR-007). */
  private void worksAt(Jwt accessToken, UUID locationId) {
    StaffMember.signedIn(accessToken, managedLocations).requireWorksAt(locationId);
  }

  static ResponseEntity<AdminLocationResponse> respond(AdminLocation location) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(location.version()).formattedTag())
        .body(AdminLocationResponse.of(location));
  }
}
