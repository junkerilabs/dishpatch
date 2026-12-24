package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.RestaurantOverview;
import dev.manish.dishpatch.platform.application.TenantLifecycle;
import dev.manish.dishpatch.platform.application.TenantProfiles;
import dev.manish.dishpatch.platform.domain.RestaurantFilter;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantStatus;
import dev.manish.dishpatch.shared.media.AttachUploadResponses;
import dev.manish.dishpatch.shared.media.ImageRequest;
import dev.manish.dishpatch.shared.media.ImageUploadRequest;
import dev.manish.dishpatch.shared.media.SignUploadResponses;
import dev.manish.dishpatch.shared.media.UploadTicket;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.Optional;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Platform operators manage tenants: open, find, rename, brand, suspend and archive (KAN-156). */
@RestController
@RequestMapping(PlatformTenantController.PATH)
@PreAuthorize("hasRole('OPERATOR')")
public class PlatformTenantController {

  static final String PATH = "/api/v1/platform/tenants";

  private static final SortAllowlist SORTABLE = SortAllowlist.of("name", "slug", "createdAt");

  private final TenantLifecycle lifecycle;
  private final TenantProfiles profiles;
  private final RestaurantOverview overview;

  PlatformTenantController(
      TenantLifecycle lifecycle, TenantProfiles profiles, RestaurantOverview overview) {
    this.lifecycle = lifecycle;
    this.profiles = profiles;
    this.overview = overview;
  }

  /**
   * Pages tenants with their plan, main domain, payouts and recent orders (KAN-320).
   *
   * @param status only tenants in this status
   * @param q text in the name, slug or a domain
   * @param planId only tenants with an open location on this plan
   * @param pageable the page and order
   * @return one page of tenants
   */
  @GetMapping
  @Operation(operationId = "listTenants", summary = "List tenants")
  public PagedModel<RestaurantResponses.TenantSummaryResponse> listTenants(
      @RequestParam(required = false) TenantStatus status,
      @Parameter(description = "Text in the name, slug or a domain") @RequestParam(required = false)
          String q,
      @Parameter(description = "Only tenants with an open location on this plan")
          @RequestParam(required = false)
          UUID planId,
      @ParameterObject @PageableDefault(size = 50, sort = "name") Pageable pageable) {
    return new PagedModel<>(
        overview
            .list(new RestaurantFilter(status, q, planId), SORTABLE.apply(pageable))
            .map(RestaurantResponses.TenantSummaryResponse::of));
  }

  /**
   * Pages the active tenants that need an operator, the one that has waited longest first
   * (KAN-320).
   *
   * @param pageable the page number and size; any sort is ignored
   * @return one page
   */
  @GetMapping("/waiting")
  @Operation(
      operationId = "listWaitingTenants",
      summary = "List the tenants that need an operator, the longest wait first")
  public PagedModel<RestaurantResponses.WaitingTenantResponse> listWaitingTenants(
      @ParameterObject @PageableDefault(size = 50) Pageable pageable) {
    return new PagedModel<>(
        overview.waiting(pageable).map(RestaurantResponses.WaitingTenantResponse::of));
  }

  /**
   * Opens a tenant.
   *
   * @param request the slug and name
   * @return the new tenant with its version
   */
  @PostMapping
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "createTenant", summary = "Open a tenant")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = @Header(name = HttpHeaders.ETAG, description = "The version"),
      content = @Content(schema = @Schema(implementation = TenantResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "Another tenant has the slug",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<TenantResponse> createTenant(
      @Valid @RequestBody TenantRequests.NewTenantRequest request) {
    Tenant tenant = lifecycle.create(request.slug(), request.name());
    return ResponseEntity.created(URI.create("%s/%s".formatted(PATH, tenant.getId())))
        .eTag(IfMatch.etag(tenant.getVersion()).formattedTag())
        .body(TenantResponse.of(tenant));
  }

  /**
   * Reads a tenant.
   *
   * @param tenantId the tenant
   * @return the tenant with its version
   */
  @GetMapping("/{tenantId}")
  @Operation(operationId = "getTenant", summary = "Read a tenant")
  public ResponseEntity<TenantResponse> getTenant(@PathVariable UUID tenantId) {
    return withVersion(profiles.get(tenantId));
  }

  /**
   * Renames a tenant.
   *
   * @param tenantId the tenant
   * @param ifMatch the version the operator read
   * @param request the new name
   * @return the tenant with its new version
   */
  @PutMapping("/{tenantId}")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "updateTenant", summary = "Rename a tenant")
  @IfMatchResponses
  public ResponseEntity<TenantResponse> updateTenant(
      @PathVariable UUID tenantId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody TenantRequests.TenantUpdateRequest request) {
    return withVersion(profiles.rename(tenantId, IfMatch.require(ifMatch), request.name()));
  }

  /**
   * Stops serving a tenant's requests.
   *
   * @param tenantId the tenant
   * @param ifMatch the version the operator read
   * @param request why, for the activity log
   * @return the tenant with its new version
   */
  @PostMapping("/{tenantId}/suspend")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "suspendTenant", summary = "Suspend a tenant")
  @IfMatchResponses
  @StatusConflictResponse
  public ResponseEntity<TenantResponse> suspendTenant(
      @PathVariable UUID tenantId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody(required = false) TenantRequests.StatusReasonRequest request) {
    return withVersion(lifecycle.suspend(tenantId, IfMatch.require(ifMatch), reason(request)));
  }

  /**
   * Serves a suspended or archived tenant's requests again.
   *
   * @param tenantId the tenant
   * @param ifMatch the version the operator read
   * @return the tenant with its new version
   */
  @PostMapping("/{tenantId}/reactivate")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "reactivateTenant", summary = "Reactivate a tenant")
  @IfMatchResponses
  @StatusConflictResponse
  public ResponseEntity<TenantResponse> reactivateTenant(
      @PathVariable UUID tenantId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    return withVersion(lifecycle.reactivate(tenantId, IfMatch.require(ifMatch)));
  }

  /**
   * Closes a tenant for good, keeping its records.
   *
   * @param tenantId the tenant
   * @param ifMatch the version the operator read
   * @param request why, for the activity log
   * @return the tenant with its new version
   */
  @PostMapping("/{tenantId}/archive")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "archiveTenant", summary = "Archive a tenant")
  @IfMatchResponses
  @StatusConflictResponse
  public ResponseEntity<TenantResponse> archiveTenant(
      @PathVariable UUID tenantId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody(required = false) TenantRequests.StatusReasonRequest request) {
    return withVersion(lifecycle.archive(tenantId, IfMatch.require(ifMatch), reason(request)));
  }

  /**
   * Reads a tenant's branding.
   *
   * @param tenantId the tenant
   * @return the branding with the tenant's version
   */
  @GetMapping("/{tenantId}/branding")
  @Operation(operationId = "getTenantBranding", summary = "Read a tenant's branding")
  public ResponseEntity<BrandingResponse> getTenantBranding(@PathVariable UUID tenantId) {
    return brandingWithVersion(profiles.get(tenantId));
  }

  /**
   * Changes a tenant's branding, as its owner could.
   *
   * @param tenantId the tenant
   * @param ifMatch the version the operator read
   * @param request the new branding
   * @return the branding with the tenant's new version
   */
  @PutMapping("/{tenantId}/branding")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "updateTenantBranding", summary = "Change a tenant's branding")
  @IfMatchResponses
  public ResponseEntity<BrandingResponse> updateTenantBranding(
      @PathVariable UUID tenantId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody BrandingRequest request) {
    return brandingWithVersion(
        profiles.changeBranding(tenantId, IfMatch.require(ifMatch), request.toBranding()));
  }

  /**
   * Signs one logo upload for a tenant, as its owner could.
   *
   * @param tenantId the tenant
   * @param file the file's type and size
   * @return where to send the file
   */
  @PostMapping("/{tenantId}/branding/logo-uploads")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "signTenantLogoUpload", summary = "Sign a logo upload for a tenant")
  @ApiResponse(responseCode = "200", description = "OK")
  @SignUploadResponses
  public UploadTicket signTenantLogoUpload(
      @PathVariable UUID tenantId, @Valid @RequestBody ImageUploadRequest file) {
    return profiles.logoTicket(tenantId, file);
  }

  /**
   * Shows an uploaded logo for a tenant, as its owner could.
   *
   * @param tenantId the tenant
   * @param ifMatch the version the operator read
   * @param request the upload's id
   * @return the branding with the tenant's new version
   */
  @PutMapping("/{tenantId}/branding/logo")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "setTenantLogo", summary = "Show an uploaded logo for a tenant")
  @IfMatchResponses
  @AttachUploadResponses
  public ResponseEntity<BrandingResponse> setTenantLogo(
      @PathVariable UUID tenantId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody ImageRequest request) {
    return brandingWithVersion(
        profiles.attachLogo(tenantId, IfMatch.require(ifMatch), request.publicId()));
  }

  private static Optional<String> reason(TenantRequests.StatusReasonRequest request) {
    return Optional.ofNullable(request).map(TenantRequests.StatusReasonRequest::reason);
  }

  private static ResponseEntity<TenantResponse> withVersion(Tenant tenant) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(tenant.getVersion()).formattedTag())
        .body(TenantResponse.of(tenant));
  }

  private static ResponseEntity<BrandingResponse> brandingWithVersion(Tenant tenant) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(tenant.getVersion()).formattedTag())
        .body(BrandingResponse.of(tenant.getBranding()));
  }

  /** Documents the 409 for a status change the tenant's status does not allow. */
  @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
  @java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)
  @ApiResponse(
      responseCode = "409",
      description = "The tenant's status does not allow this change",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @interface StatusConflictResponse {}
}
