package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.IntegrationConnectionTest.ConnectionResult;
import dev.manish.dishpatch.location.application.IntegrationSettings;
import dev.manish.dishpatch.location.application.IntegrationSettings.Changes;
import dev.manish.dishpatch.location.application.IntegrationSettings.View;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.web.IfMatch;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * A location's integrations, such as its own Stripe account, managed by the restaurant's owner
 * (KAN-145). Secrets can be written but only read back masked.
 */
@RestController
@PreAuthorize("hasRole('OWNER')")
public class IntegrationController {

  private static final String LIST_PATH = "/api/v1/locations/{locationId}/integrations";
  private static final String ONE_PATH = LIST_PATH + "/{provider}";

  private final IntegrationSettings settings;

  /**
   * Creates the controller.
   *
   * @param settings reads and changes integrations
   */
  public IntegrationController(IntegrationSettings settings) {
    this.settings = settings;
  }

  /**
   * Every provider's integration at a location, connected or not.
   *
   * @param locationId the location
   * @return the integrations
   */
  @GetMapping(LIST_PATH)
  @Operation(operationId = "listLocationIntegrations", summary = "List a location's integrations")
  public List<IntegrationResponse> listLocationIntegrations(@PathVariable UUID locationId) {
    return settings.list(locationId).stream().map(IntegrationResponse::of).toList();
  }

  /**
   * Connects an integration or changes it.
   *
   * @param locationId the location
   * @param provider the provider
   * @param request what to change
   * @param ifMatch the version last read; {@code "0"} before the first connection
   * @return the integration with its new version
   */
  @PutMapping(ONE_PATH)
  @Operation(
      operationId = "saveLocationIntegration",
      summary = "Connect or change a location's integration")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers =
          @Header(name = HttpHeaders.ETAG, description = "The integration's version, for a change"),
      content = @Content(schema = @Schema(implementation = IntegrationResponse.class)))
  public ResponseEntity<IntegrationResponse> saveLocationIntegration(
      @PathVariable UUID locationId,
      @PathVariable IntegrationProvider provider,
      @Valid @RequestBody IntegrationRequest request,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    View saved = settings.save(locationId, provider, IfMatch.require(ifMatch), request.toChanges());
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(saved.version()).formattedTag())
        .body(IntegrationResponse.of(saved));
  }

  /**
   * Disconnects an integration, removing its settings and secrets.
   *
   * @param locationId the location
   * @param provider the provider
   * @return no content
   */
  @DeleteMapping(ONE_PATH)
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
   * Checks the saved credentials with the provider.
   *
   * @param locationId the location
   * @param provider the provider
   * @return whether the provider accepted them
   */
  @PostMapping(ONE_PATH + "/test")
  @Operation(
      operationId = "testLocationIntegration",
      summary = "Check a location's saved credentials with the provider")
  public ConnectionResponse testLocationIntegration(
      @PathVariable UUID locationId, @PathVariable IntegrationProvider provider) {
    ConnectionResult result = settings.test(locationId, provider);
    return new ConnectionResponse(result.connected(), result.detail());
  }

  /**
   * What to change. Leave out {@code settings} to keep them, and any secret to keep it.
   *
   * @param settings the non-secret settings, replacing them all
   * @param secrets the secrets to replace, by name; written only, never read back
   * @param enabled true to turn the integration on, false to turn it off
   */
  @Schema(name = "IntegrationRequest")
  record IntegrationRequest(
      Map<String, String> settings, Map<String, String> secrets, Boolean enabled) {

    Changes toChanges() {
      return new Changes(settings, secrets, enabled);
    }
  }

  /**
   * An integration as the owner sees it.
   *
   * @param provider the provider
   * @param connected whether anything is saved
   * @param enabled whether it is on
   * @param settings the non-secret settings by name
   * @param secrets each saved secret by name, masked to at most its last four characters
   * @param version the version, which the ETag of a change also carries
   */
  @Schema(name = "IntegrationResponse")
  record IntegrationResponse(
      IntegrationProvider provider,
      boolean connected,
      boolean enabled,
      Map<String, String> settings,
      Map<String, String> secrets,
      long version) {

    static IntegrationResponse of(View view) {
      return new IntegrationResponse(
          view.provider(),
          view.connected(),
          view.enabled(),
          view.settings(),
          view.secrets(),
          view.version());
    }
  }

  /**
   * What the provider said about the saved credentials.
   *
   * @param connected whether it accepted them
   * @param detail what went wrong, or that they work
   */
  @Schema(name = "IntegrationTestResponse")
  record ConnectionResponse(boolean connected, String detail) {}
}
