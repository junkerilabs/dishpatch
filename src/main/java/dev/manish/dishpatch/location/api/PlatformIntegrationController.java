package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.IntegrationConnectionTest.ConnectionResult;
import dev.manish.dishpatch.location.api.IntegrationController.ConnectionResponse;
import dev.manish.dishpatch.location.api.IntegrationController.IntegrationRequest;
import dev.manish.dishpatch.location.api.IntegrationController.IntegrationResponse;
import dev.manish.dishpatch.location.application.IntegrationSettings;
import dev.manish.dishpatch.location.application.IntegrationSettings.View;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.tenancy.TenantDirectory;
import dev.manish.dishpatch.shared.web.IfMatch;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Platform operators help set up a tenant's location integrations with the owner's own use cases,
 * run inside the chosen tenant, so secrets stay write-only and masked and the tenant's audit log
 * records the operator (KAN-161).
 */
@RestController
@RequestMapping(PlatformIntegrationController.PATH)
@PreAuthorize("hasRole('OPERATOR')")
public class PlatformIntegrationController {

  static final String PATH =
      "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/integrations";

  private final IntegrationSettings settings;
  private final TenantDirectory tenants;

  PlatformIntegrationController(IntegrationSettings settings, TenantDirectory tenants) {
    this.settings = settings;
    this.tenants = tenants;
  }

  /**
   * Every provider's integration at one of a tenant's locations, secrets masked.
   *
   * @param tenantId the tenant
   * @param locationId the location
   * @return the integrations
   */
  @GetMapping
  @Operation(
      operationId = "listTenantLocationIntegrations",
      summary = "List a tenant's location's integrations")
  public List<IntegrationResponse> listTenantLocationIntegrations(
      @PathVariable UUID tenantId, @PathVariable UUID locationId) {
    return tenants.within(
        tenantId, () -> settings.list(locationId).stream().map(IntegrationResponse::of).toList());
  }

  /**
   * Connects or changes one of a tenant's location's integrations.
   *
   * @param tenantId the tenant
   * @param locationId the location
   * @param provider the provider
   * @param request what to change; secrets are written only
   * @param ifMatch the version last read; {@code "0"} before the first connection
   * @return the integration with its new version, secrets masked
   */
  @PutMapping("/{provider}")
  @Operation(
      operationId = "saveTenantLocationIntegration",
      summary = "Connect or change a tenant's location's integration")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers =
          @Header(name = HttpHeaders.ETAG, description = "The integration's version, for a change"),
      content = @Content(schema = @Schema(implementation = IntegrationResponse.class)))
  public ResponseEntity<IntegrationResponse> saveTenantLocationIntegration(
      @PathVariable UUID tenantId,
      @PathVariable UUID locationId,
      @PathVariable IntegrationProvider provider,
      @Valid @RequestBody IntegrationRequest request,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    IfMatch precondition = IfMatch.require(ifMatch);
    View saved =
        tenants.within(
            tenantId, () -> settings.save(locationId, provider, precondition, request.toChanges()));
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(saved.version()).formattedTag())
        .body(IntegrationResponse.of(saved));
  }

  /**
   * Disconnects one of a tenant's location's integrations, removing its settings and secrets.
   *
   * @param tenantId the tenant
   * @param locationId the location
   * @param provider the provider
   * @return no content
   */
  @DeleteMapping("/{provider}")
  @Operation(
      operationId = "disconnectTenantLocationIntegration",
      summary = "Disconnect a tenant's location's integration")
  @ApiResponse(responseCode = "204", description = "Disconnected")
  public ResponseEntity<Void> disconnectTenantLocationIntegration(
      @PathVariable UUID tenantId,
      @PathVariable UUID locationId,
      @PathVariable IntegrationProvider provider) {
    tenants.within(
        tenantId,
        () -> {
          settings.disconnect(locationId, provider);
          return null;
        });
    return ResponseEntity.noContent().build();
  }

  /**
   * Checks one of a tenant's location's saved credentials with the provider.
   *
   * @param tenantId the tenant
   * @param locationId the location
   * @param provider the provider
   * @return whether the provider accepted them
   */
  @PostMapping("/{provider}/test")
  @Operation(
      operationId = "testTenantLocationIntegration",
      summary = "Check a tenant's location's saved credentials with the provider")
  public ConnectionResponse testTenantLocationIntegration(
      @PathVariable UUID tenantId,
      @PathVariable UUID locationId,
      @PathVariable IntegrationProvider provider) {
    return tenants.within(
        tenantId,
        () -> {
          ConnectionResult result = settings.test(locationId, provider);
          return new ConnectionResponse(result.connected(), result.detail());
        });
  }
}
