package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.api.IntegrationBodies.IntegrationRequest;
import dev.manish.dishpatch.location.api.IntegrationBodies.IntegrationResponse;
import dev.manish.dishpatch.location.api.IntegrationBodies.IntegrationTestResponse;
import dev.manish.dishpatch.location.application.IntegrationSettings;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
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
 * A location's accounts with the providers it connects itself, such as DoorDash Drive, managed by
 * the restaurant's owner (KAN-145). Secrets can be written but only read back masked.
 */
@RestController
@RequestMapping(IntegrationController.PATH)
@PreAuthorize("hasRole('OWNER')")
public class IntegrationController {

  static final String PATH = "/api/v1/admin/locations/{locationId}/integrations";

  private final IntegrationSettings settings;

  IntegrationController(IntegrationSettings settings) {
    this.settings = settings;
  }

  /**
   * Every provider's integration at a location, connected or not.
   *
   * @param locationId the location
   * @return the integrations
   */
  @GetMapping
  @Operation(operationId = "listLocationIntegrations", summary = "List a location's integrations")
  public List<IntegrationResponse> listLocationIntegrations(@PathVariable UUID locationId) {
    return IntegrationBodies.list(settings.list(locationId));
  }

  /**
   * Connects an integration of a location or changes it.
   *
   * @param locationId the location
   * @param provider the provider
   * @param ifMatch the version last read; {@code "0"} before the first connection
   * @param request what to change; secrets are written only
   * @return the integration with its new version
   */
  @PutMapping("/{provider}")
  @Operation(
      operationId = "saveLocationIntegration",
      summary = "Connect or change a location's integration")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "422",
      description = "A setting or secret is not the provider's, not in its form, or missing",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<IntegrationResponse> saveLocationIntegration(
      @PathVariable UUID locationId,
      @PathVariable IntegrationProvider provider,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody IntegrationRequest request) {
    return IntegrationBodies.respond(
        settings.save(locationId, provider, IfMatch.require(ifMatch), request.toChanges()));
  }

  /**
   * Disconnects an integration of a location, removing its settings and secrets.
   *
   * @param locationId the location
   * @param provider the provider
   * @return no content
   */
  @DeleteMapping("/{provider}")
  @Operation(
      operationId = "disconnectLocationIntegration",
      summary = "Disconnect a location's integration and remove its secrets")
  @ApiResponse(responseCode = "204", description = "Disconnected")
  public ResponseEntity<Void> disconnectLocationIntegration(
      @PathVariable UUID locationId, @PathVariable IntegrationProvider provider) {
    settings.disconnect(locationId, provider);
    return ResponseEntity.noContent().build();
  }

  /**
   * Checks the saved credentials of a location with the provider, changing nothing there.
   *
   * @param locationId the location
   * @param provider the provider
   * @return whether the provider accepted them
   */
  @PostMapping("/{provider}/test")
  @Operation(
      operationId = "testLocationIntegration",
      summary = "Check a location's saved credentials with the provider")
  public IntegrationTestResponse testLocationIntegration(
      @PathVariable UUID locationId, @PathVariable IntegrationProvider provider) {
    return IntegrationTestResponse.of(settings.test(locationId, provider));
  }
}
