package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.api.CateringResponses.SettingsResponse;
import dev.manish.dishpatch.location.api.CateringResponses.TermsResponse;
import dev.manish.dishpatch.location.application.CateringSettingsService;
import dev.manish.dishpatch.location.application.CateringSettingsService.Versioned;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * What a location accepts as a catering order (KAN-302): its owner and its managers change it
 * (BR-007), and anyone reads what a guest needs to know.
 */
@RestController
public class CateringController {

  private static final String SETTINGS_PATH =
      "/api/v1/admin/locations/{locationId}/catering-settings";

  private final CateringSettingsService catering;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param catering reads and changes the settings
   * @param managedLocations the locations a manager manages
   */
  public CateringController(CateringSettingsService catering, ManagedLocations managedLocations) {
    this.catering = catering;
    this.managedLocations = managedLocations;
  }

  /**
   * What a guest needs to know to order catering from a location.
   *
   * @param locationId the location
   * @return whether it caters, when, and its limits
   */
  @GetMapping("/api/v1/locations/{locationId}/catering")
  @PermitAll
  @Operation(
      operationId = "getCatering",
      summary = "Read whether a location caters, when, and its limits")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "No such location, or it is archived",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<TermsResponse> getCatering(@PathVariable UUID locationId) {
    return ResponseEntity.ok()
        .cacheControl(PublicLocationController.CACHE)
        .varyBy(PublicLocationController.TENANT_HEADER)
        .body(TermsResponse.of(catering.terms(locationId)));
  }

  /**
   * A location's catering settings.
   *
   * @param locationId the location
   * @param accessToken the signed-in owner or manager
   * @return the settings with their version
   */
  @GetMapping(SETTINGS_PATH)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Read what a location accepts as a catering order")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = SettingsResponse.class)))
  public ResponseEntity<SettingsResponse> getCateringSettings(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    return respond(catering.read(StaffMember.signedIn(accessToken, managedLocations), locationId));
  }

  /**
   * Replaces a location's catering settings.
   *
   * @param locationId the location
   * @param request the new settings
   * @param ifMatch the version the caller last read
   * @param accessToken the signed-in owner or manager
   * @return the settings with their new version
   */
  @PutMapping(SETTINGS_PATH)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(summary = "Turn catering on or off and choose its hours and limits")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"),
      content = @Content(schema = @Schema(implementation = SettingsResponse.class)))
  public ResponseEntity<SettingsResponse> changeCateringSettings(
      @PathVariable UUID locationId,
      @Valid @RequestBody CateringRequest request,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    return respond(
        catering.change(
            StaffMember.signedIn(accessToken, managedLocations),
            locationId,
            IfMatch.require(ifMatch),
            request.rules(),
            request.hours().stream().map(LocationRequests.WindowRequest::toWindow).toList()));
  }

  private static ResponseEntity<SettingsResponse> respond(Versioned settings) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(settings.version()).formattedTag())
        .body(SettingsResponse.of(settings));
  }
}
