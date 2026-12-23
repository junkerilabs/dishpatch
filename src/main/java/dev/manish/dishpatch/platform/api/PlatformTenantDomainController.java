package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.TenantDomains;
import dev.manish.dishpatch.platform.domain.TenantDomain;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Platform operators attach, verify and remove tenants' storefront domains (KAN-158). */
@RestController
@RequestMapping(PlatformTenantDomainController.PATH)
@PreAuthorize("hasRole('OPERATOR')")
public class PlatformTenantDomainController {

  static final String PATH = "/api/v1/platform/tenants/{tenantId}/domains";

  private final TenantDomains domains;

  PlatformTenantDomainController(TenantDomains domains) {
    this.domains = domains;
  }

  /**
   * Lists a tenant's domains.
   *
   * @param tenantId the tenant
   * @return its domains in alphabetical order
   */
  @GetMapping
  @Operation(operationId = "listTenantDomains", summary = "List a tenant's domains")
  public List<TenantDomainResponse> listTenantDomains(@PathVariable UUID tenantId) {
    return domains.list(tenantId).stream().map(TenantDomainResponse::of).toList();
  }

  /**
   * Adds an unverified domain, which routes nothing until it is verified.
   *
   * @param tenantId the tenant
   * @param request the host name
   * @return the new domain with the TXT record the tenant publishes
   */
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @PostMapping
  @Operation(operationId = "addTenantDomain", summary = "Add a domain to a tenant")
  @ApiResponse(
      responseCode = "201",
      description = "Added, not yet verified",
      content = @Content(schema = @Schema(implementation = TenantDomainResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "A tenant already has the domain, or this one has the most it may",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<TenantDomainResponse> addTenantDomain(
      @PathVariable UUID tenantId, @Valid @RequestBody NewDomainRequest request) {
    TenantDomain domain = domains.add(tenantId, request.domain());
    return ResponseEntity.created(
            URI.create(
                "%s/%s".formatted(PATH.replace("{tenantId}", tenantId.toString()), domain.getId())))
        .body(TenantDomainResponse.of(domain));
  }

  /**
   * Checks the domain's TXT record and, when it holds the token, lets the domain route requests.
   *
   * @param tenantId the tenant
   * @param domainId the domain
   * @return the domain, verified
   */
  @PostMapping("/{domainId}/verification")
  @Operation(operationId = "verifyTenantDomain", summary = "Verify a tenant's domain by DNS")
  @ApiResponse(
      responseCode = "200",
      description = "Verified",
      content = @Content(schema = @Schema(implementation = TenantDomainResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "No TXT record holds the verification token",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public TenantDomainResponse verifyTenantDomain(
      @PathVariable UUID tenantId, @PathVariable UUID domainId) {
    return TenantDomainResponse.of(domains.verify(tenantId, domainId));
  }

  /**
   * Removes a domain, so it stops routing requests at once.
   *
   * @param tenantId the tenant
   * @param domainId the domain
   * @return no content
   */
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @DeleteMapping("/{domainId}")
  @Operation(operationId = "removeTenantDomain", summary = "Remove a tenant's domain")
  @ApiResponse(responseCode = "204", description = "Removed")
  public ResponseEntity<Void> removeTenantDomain(
      @PathVariable UUID tenantId, @PathVariable UUID domainId) {
    domains.remove(tenantId, domainId);
    return ResponseEntity.noContent().build();
  }

  /**
   * A domain to add.
   *
   * @param domain the host name; international names are accepted
   */
  record NewDomainRequest(
      @Schema(example = "order.pastapalace.com") @NotBlank @Size(max = 253) String domain) {}
}
