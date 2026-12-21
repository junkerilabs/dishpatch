package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.Storefronts;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The tenant's branding and legal links (KAN-80). Managers read them; only owners change them,
 * because they apply to the whole business.
 */
@RestController
@RequestMapping(BrandingController.PATH)
public class BrandingController {

  static final String PATH = "/api/v1/admin/branding";

  private final Storefronts storefronts;

  /**
   * Creates the controller.
   *
   * @param storefronts the branding use cases
   */
  public BrandingController(Storefronts storefronts) {
    this.storefronts = storefronts;
  }

  /**
   * The tenant's branding, with its version.
   *
   * @return the branding and its {@code ETag}
   */
  @GetMapping
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(operationId = "getBranding", summary = "Get the business's branding and legal links")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"))
  public ResponseEntity<BrandingResponse> getBranding() {
    return withVersion(storefronts.tenant());
  }

  /**
   * Replaces the tenant's branding.
   *
   * @param ifMatch the {@code ETag} from the last read
   * @param request the branding; a missing part clears it
   * @return the branding with its new {@code ETag}
   */
  @PutMapping
  @PreAuthorize("hasRole('OWNER')")
  @Operation(
      operationId = "updateBranding",
      summary = "Change the business's branding and legal links")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The new version"),
      content = @Content(schema = @Schema(implementation = BrandingResponse.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The branding changed since the If-Match version was read",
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
  public ResponseEntity<BrandingResponse> updateBranding(
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody BrandingRequest request) {
    return withVersion(storefronts.changeBranding(IfMatch.require(ifMatch), request.toBranding()));
  }

  private static ResponseEntity<BrandingResponse> withVersion(Tenant tenant) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(tenant.getVersion()).formattedTag())
        .body(BrandingResponse.of(tenant.getBranding()));
  }
}
