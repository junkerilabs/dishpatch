package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.api.IntegrationBodies.IntegrationRequest;
import dev.manish.dishpatch.location.api.IntegrationBodies.IntegrationResponse;
import dev.manish.dishpatch.location.api.IntegrationBodies.IntegrationTestResponse;
import dev.manish.dishpatch.location.application.IntegrationSettings;
import dev.manish.dishpatch.shared.tenancy.TenantDirectory;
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
 * Platform operators help set up a tenant's location integrations (KAN-161) with the owner's own
 * use cases, run inside the chosen tenant: secrets stay write-only and masked, and the tenant's
 * audit log records the operator. Any operator reads them; an administrator changes and tests them.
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
   * Every provider's integration at a tenant's location, connected or not.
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
    return IntegrationBodies.list(tenants.within(tenantId, () -> settings.list(locationId)));
  }

  /**
   * Connects an integration of a tenant's location or changes it.
   *
   * @param tenantId the tenant
   * @param locationId the location
   * @param provider the provider
   * @param ifMatch the version last read; {@code "0"} before the first connection
   * @param request what to change; secrets are written only
   * @return the integration with its new version
   */
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @PutMapping("/{provider}")
  @Operation(
      operationId = "saveTenantLocationIntegration",
      summary = "Connect or change a tenant's location's integration")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "422",
      description = "A setting or secret is not the provider's, not in its form, or missing",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<IntegrationResponse> saveTenantLocationIntegration(
      @PathVariable UUID tenantId,
      @PathVariable UUID locationId,
      @PathVariable IntegrationProvider provider,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody IntegrationRequest request) {
    IfMatch precondition = IfMatch.require(ifMatch);
    return IntegrationBodies.respond(
        tenants.within(
            tenantId,
            () -> settings.save(locationId, provider, precondition, request.toChanges())));
  }

  /**
   * Disconnects an integration of a tenant's location, removing its settings and secrets.
   *
   * @param tenantId the tenant
   * @param locationId the location
   * @param provider the provider
   * @return no content
   */
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @DeleteMapping("/{provider}")
  @Operation(
      operationId = "disconnectTenantLocationIntegration",
      summary = "Disconnect a tenant's location's integration and remove its secrets")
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
   * Checks the saved credentials of a tenant's location with the provider, changing nothing there.
   *
   * @param tenantId the tenant
   * @param locationId the location
   * @param provider the provider
   * @return whether the provider accepted them
   */
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @PostMapping("/{provider}/test")
  @Operation(
      operationId = "testTenantLocationIntegration",
      summary = "Check a tenant's location's saved credentials with the provider")
  public IntegrationTestResponse testTenantLocationIntegration(
      @PathVariable UUID tenantId,
      @PathVariable UUID locationId,
      @PathVariable IntegrationProvider provider) {
    return IntegrationTestResponse.of(
        tenants.within(tenantId, () -> settings.test(locationId, provider)));
  }
}
