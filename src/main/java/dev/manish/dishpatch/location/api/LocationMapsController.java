package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.application.AdminLocation;
import dev.manish.dishpatch.location.application.LocationGeocoding;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Google Maps for the staff screens: puts a location on the map from its address, with the server
 * key kept on the server, and gives the staff map its browser key. Managers act only at the
 * locations they work at (BR-007).
 */
@RestController
@RequestMapping("/api/v1/admin/locations/{locationId}")
public class LocationMapsController {

  private final LocationGeocoding geocoding;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param geocoding the map use cases
   * @param managedLocations reads the locations a manager works at
   */
  public LocationMapsController(LocationGeocoding geocoding, ManagedLocations managedLocations) {
    this.geocoding = geocoding;
    this.managedLocations = managedLocations;
  }

  /**
   * The key the staff map loads in the browser.
   *
   * @param locationId the location the map is for
   * @param accessToken the caller's access token
   * @return the browser key, or none when it is not configured
   */
  @GetMapping("/maps-config")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "getMapsConfig", summary = "Get the staff map's Google Maps key")
  @ApiResponse(responseCode = "200", description = "OK")
  public MapsConfigResponse mapsConfig(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    return new MapsConfigResponse(geocoding.browserKey(locationId).orElse(null));
  }

  /**
   * Finds where the location's address is and saves the point. Repeat lookups of the same address
   * use the stored answer.
   *
   * @param locationId the location id
   * @param accessToken the caller's access token
   * @return the location with its coordinates and new {@code ETag}
   */
  @PostMapping("/geocode")
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      operationId = "geocodeLocation",
      summary = "Put a location on the map from its address")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The new version"),
      content = @Content(schema = @Schema(implementation = AdminLocationResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The address changed while it was looked up",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "Google found no place for the address",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "502",
      description = "Google Maps could not be reached or refused the request",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "503",
      description = "No Google Maps server key is configured",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<AdminLocationResponse> geocode(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    worksAt(accessToken, locationId);
    AdminLocation location = geocoding.geocode(locationId);
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(location.version()).formattedTag())
        .body(AdminLocationResponse.of(location));
  }

  /** Managers act only at their own locations (BR-007). */
  private void worksAt(Jwt accessToken, UUID locationId) {
    StaffMember.signedIn(accessToken, managedLocations).requireWorksAt(locationId);
  }
}
