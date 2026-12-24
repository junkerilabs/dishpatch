package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.LogoUploads;
import dev.manish.dishpatch.platform.application.Storefronts;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.media.AttachUploadResponses;
import dev.manish.dishpatch.shared.media.ImageRequest;
import dev.manish.dishpatch.shared.media.ImageUploadRequest;
import dev.manish.dishpatch.shared.media.SignUploadResponses;
import dev.manish.dishpatch.shared.media.UploadTicket;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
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
import org.springframework.web.bind.annotation.PostMapping;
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
  private final LogoUploads logos;

  /**
   * Creates the controller.
   *
   * @param storefronts the branding use cases
   * @param logos the logo upload use cases
   */
  public BrandingController(Storefronts storefronts, LogoUploads logos) {
    this.storefronts = storefronts;
    this.logos = logos;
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

  /**
   * Signs one logo upload.
   *
   * @param file the file's type and size
   * @return where to send the file
   */
  @PostMapping("/logo-uploads")
  @PreAuthorize("hasRole('OWNER')")
  @Operation(operationId = "signLogoUpload", summary = "Sign a logo upload")
  @ApiResponse(responseCode = "200", description = "OK")
  @SignUploadResponses
  public UploadTicket signLogoUpload(@Valid @RequestBody ImageUploadRequest file) {
    return logos.ticket(file);
  }

  /**
   * Shows an uploaded logo. Changing the branding without its {@code logoUrl} removes it again.
   *
   * @param ifMatch the {@code ETag} from the last read
   * @param request the upload's id
   * @return the branding with its new {@code ETag}
   */
  @PutMapping("/logo")
  @PreAuthorize("hasRole('OWNER')")
  @Operation(operationId = "setLogo", summary = "Show an uploaded logo")
  @IfMatchResponses
  @AttachUploadResponses
  public ResponseEntity<BrandingResponse> setLogo(
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody ImageRequest request) {
    return withVersion(logos.attach(IfMatch.require(ifMatch), request.publicId()));
  }

  private static ResponseEntity<BrandingResponse> withVersion(Tenant tenant) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(tenant.getVersion()).formattedTag())
        .body(BrandingResponse.of(tenant.getBranding()));
  }
}
