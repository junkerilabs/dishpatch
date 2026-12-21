package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.api.DeliveryZoneRequests.DeliveryZoneRequest;
import dev.manish.dishpatch.location.application.DeliveryZones;
import dev.manish.dishpatch.location.domain.DeliveryZone;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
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
 * Staff endpoints for a location's delivery zones. A radius zone measures from the location's
 * point, so the location needs geocoding first; an area zone does not. Managers act only at the
 * locations they work at (BR-007).
 */
@RestController
@RequestMapping("/api/v1/admin/locations/{locationId}/delivery-zones")
public class DeliveryZoneController {

  private final DeliveryZones zones;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param zones the delivery zone use cases
   * @param managedLocations reads the locations a manager works at
   */
  public DeliveryZoneController(DeliveryZones zones, ManagedLocations managedLocations) {
    this.zones = zones;
    this.managedLocations = managedLocations;
  }

  /**
   * Lists a location's zones by name.
   *
   * @param locationId the location
   * @param accessToken the caller's access token
   * @return the zones
   */
  @GetMapping
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "listDeliveryZones", summary = "List a location's delivery zones")
  @ApiResponse(responseCode = "200", description = "OK")
  public List<DeliveryZoneResponse> list(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    return zones.list(locationId).stream().map(DeliveryZoneResponse::of).toList();
  }

  /**
   * Adds a zone.
   *
   * @param locationId the location
   * @param request the zone
   * @param accessToken the caller's access token
   * @return the new zone, with its {@code Location} and {@code ETag}
   */
  @PostMapping
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "createDeliveryZone", summary = "Add a delivery zone")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = {
        @Header(name = HttpHeaders.LOCATION, description = "The new zone"),
        @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match")
      },
      content = @Content(schema = @Schema(implementation = DeliveryZoneResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "Another zone of the location has the name, or it has 20 zones already",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<DeliveryZoneResponse> create(
      @PathVariable UUID locationId,
      @Valid @RequestBody DeliveryZoneRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    DeliveryZone zone = zones.create(locationId, request.toShape(), request.toTerms());
    return ResponseEntity.created(
            URI.create(
                "/api/v1/admin/locations/%s/delivery-zones/%s".formatted(locationId, zone.getId())))
        .eTag(IfMatch.etag(zone.getVersion()).formattedTag())
        .body(DeliveryZoneResponse.of(zone));
  }

  /**
   * Replaces a zone.
   *
   * @param locationId the location
   * @param zoneId the zone
   * @param ifMatch the {@code ETag} from the last read
   * @param request the zone
   * @param accessToken the caller's access token
   * @return the zone with its new {@code ETag}
   */
  @PutMapping("/{zoneId}")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "updateDeliveryZone", summary = "Change a delivery zone")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The new version"),
      content = @Content(schema = @Schema(implementation = DeliveryZoneResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "Another zone of the location has the name",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The zone changed since the If-Match version was read",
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
  public ResponseEntity<DeliveryZoneResponse> update(
      @PathVariable UUID locationId,
      @PathVariable UUID zoneId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody DeliveryZoneRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    DeliveryZone zone =
        zones.update(
            locationId, zoneId, IfMatch.require(ifMatch), request.toShape(), request.toTerms());
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(zone.getVersion()).formattedTag())
        .body(DeliveryZoneResponse.of(zone));
  }

  /**
   * Removes a zone.
   *
   * @param locationId the location
   * @param zoneId the zone
   * @param accessToken the caller's access token
   * @return an empty 204
   */
  @DeleteMapping("/{zoneId}")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "deleteDeliveryZone", summary = "Remove a delivery zone")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> delete(
      @PathVariable UUID locationId,
      @PathVariable UUID zoneId,
      @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    zones.delete(locationId, zoneId);
    return ResponseEntity.noContent().build();
  }

  /** Managers act only at their own locations (BR-007). */
  private void worksAt(Jwt accessToken, UUID locationId) {
    StaffMember.signedIn(accessToken, managedLocations).requireWorksAt(locationId);
  }
}
