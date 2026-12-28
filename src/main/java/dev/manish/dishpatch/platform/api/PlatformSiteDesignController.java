package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.SiteDesigns;
import dev.manish.dishpatch.platform.application.SiteDesigns.DesignView;
import dev.manish.dishpatch.platform.application.SitePreviews;
import dev.manish.dishpatch.platform.domain.SiteLook;
import dev.manish.dishpatch.platform.domain.SiteSectionOrder;
import dev.manish.dishpatch.shared.tenancy.TenantDirectory;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Dishpatch's side of a restaurant's website design (KAN-311): operators read and preview it, and
 * administrators pick the look and arrange the home page's sections, both live as soon as they save
 * them. They never change or publish the owner's words. It runs inside the chosen tenant, so the
 * change lands in the tenant's own audit log marked as an operator's.
 */
@RestController
@RequestMapping(PlatformSiteDesignController.PATH)
@PreAuthorize("hasRole('OPERATOR')")
public class PlatformSiteDesignController {

  static final String PATH = "/api/v1/platform/tenants/{tenantId}/site-design";

  private final SiteDesigns designs;
  private final SitePreviews previews;
  private final TenantDirectory tenants;

  /**
   * Creates the controller.
   *
   * @param designs the design
   * @param previews makes preview links
   * @param tenants opens the chosen tenant
   */
  public PlatformSiteDesignController(
      SiteDesigns designs, SitePreviews previews, TenantDirectory tenants) {
    this.designs = designs;
    this.previews = previews;
    this.tenants = tenants;
  }

  /**
   * A tenant's design.
   *
   * @param tenantId the tenant
   * @return the design and its {@code ETag}
   */
  @GetMapping
  @Operation(operationId = "getTenantSiteDesign", summary = "Get a tenant's website design")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"))
  public ResponseEntity<ManagedSiteDesignResponse> getTenantSiteDesign(
      @PathVariable UUID tenantId) {
    return withVersion(tenants.within(tenantId, designs::view));
  }

  /**
   * Picks a tenant's look.
   *
   * @param tenantId the tenant
   * @param ifMatch the {@code ETag} from the last read
   * @param look the look
   * @param accessToken the operator
   * @return the design with its new {@code ETag}
   */
  @PutMapping("/look")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(
      operationId = "updateTenantSiteLook",
      summary = "Pick a tenant's theme and layout, live at once")
  @IfMatchResponses
  public ResponseEntity<ManagedSiteDesignResponse> updateTenantSiteLook(
      @PathVariable UUID tenantId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody SiteLook look,
      @AuthenticationPrincipal Jwt accessToken) {
    IfMatch precondition = IfMatch.require(ifMatch);
    UUID operatorId = UUID.fromString(accessToken.getSubject());
    return withVersion(
        tenants.within(tenantId, () -> designs.changeLook(precondition, look, operatorId)));
  }

  /**
   * Arranges a tenant's home page sections.
   *
   * @param tenantId the tenant
   * @param ifMatch the {@code ETag} from the last read
   * @param order every published section in its new place, and any new ones
   * @param accessToken the operator
   * @return the design with its new {@code ETag}
   */
  @PutMapping("/sections")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(
      operationId = "arrangeTenantSiteSections",
      summary = "Show, hide, reorder and add a tenant's home page sections, live at once",
      description =
          "Name every section of the published home page once. The owner's draft gets the same"
              + " changes, and its unpublished words stay unpublished.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "422",
      description =
          "SITE_SECTIONS_MISMATCH: the list misses a published section, names one twice or gives"
              + " the wrong type. SITE_SECTIONS_FULL: the owner's draft has no room for a new one",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<ManagedSiteDesignResponse> arrangeTenantSiteSections(
      @PathVariable UUID tenantId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody SiteSectionOrder order,
      @AuthenticationPrincipal Jwt accessToken) {
    IfMatch precondition = IfMatch.require(ifMatch);
    UUID operatorId = UUID.fromString(accessToken.getSubject());
    return withVersion(
        tenants.within(tenantId, () -> designs.arrangeSections(precondition, order, operatorId)));
  }

  /**
   * Makes a private link that opens the tenant's storefront with a look before it is saved.
   *
   * @param tenantId the tenant
   * @param look the look to try out; the tenant's own when there is no body
   * @return the link's token and when it stops working
   */
  @PostMapping("/preview-links")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "createTenantSitePreviewLink",
      summary = "Make a private link that shows a look on a tenant's site without saving it")
  public SitePreviewLinkResponse createTenantSitePreviewLink(
      @PathVariable UUID tenantId, @Valid @RequestBody(required = false) SiteLook look) {
    return SitePreviewLinkResponse.of(
        tenants.within(tenantId, () -> previews.create(Optional.ofNullable(look))));
  }

  private static ResponseEntity<ManagedSiteDesignResponse> withVersion(DesignView design) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(design.version()).formattedTag())
        .body(ManagedSiteDesignResponse.forOperators(design));
  }
}
