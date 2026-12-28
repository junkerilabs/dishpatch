package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.SiteDesigns;
import dev.manish.dishpatch.platform.application.SiteDesigns.DesignView;
import dev.manish.dishpatch.platform.application.SitePictures;
import dev.manish.dishpatch.platform.application.SitePreviews;
import dev.manish.dishpatch.platform.domain.SiteContent;
import dev.manish.dishpatch.shared.media.AttachUploadResponses;
import dev.manish.dishpatch.shared.media.ImageRequest;
import dev.manish.dishpatch.shared.media.ImageUploadRequest;
import dev.manish.dishpatch.shared.media.SignUploadResponses;
import dev.manish.dishpatch.shared.media.UploadTicket;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The restaurant's side of its website design (KAN-311). Managers read and preview it; only owners
 * change the content, because it speaks for the whole business. Nobody here changes the look, which
 * Dishpatch sets.
 */
@RestController
@RequestMapping(AdminSiteDesignController.PATH)
public class AdminSiteDesignController {

  static final String PATH = "/api/v1/admin/site-design";

  private final SiteDesigns designs;
  private final SitePreviews previews;
  private final SitePictures pictures;

  /**
   * Creates the controller.
   *
   * @param designs the design
   * @param previews makes preview links
   * @param pictures signs and checks picture uploads
   */
  public AdminSiteDesignController(
      SiteDesigns designs, SitePreviews previews, SitePictures pictures) {
    this.designs = designs;
    this.previews = previews;
    this.pictures = pictures;
  }

  /**
   * The design with the owner's draft.
   *
   * @return the design and its {@code ETag}
   */
  @GetMapping
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      operationId = "getManagedSiteDesign",
      summary = "Get the website design, with the draft and what is published")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"))
  public ResponseEntity<ManagedSiteDesignResponse> getManagedSiteDesign() {
    return withVersion(designs.view());
  }

  /**
   * Replaces the draft.
   *
   * @param ifMatch the {@code ETag} from the last read
   * @param content the whole content; a missing part is cleared
   * @param accessToken the owner
   * @return the design with its new {@code ETag}
   */
  @PutMapping("/draft")
  @PreAuthorize("hasRole('OWNER')")
  @Operation(
      operationId = "saveSiteDesignDraft",
      summary = "Save the home page content as a draft, which visitors do not see")
  @IfMatchResponses
  public ResponseEntity<ManagedSiteDesignResponse> saveSiteDesignDraft(
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody SiteContent content,
      @AuthenticationPrincipal Jwt accessToken) {
    return withVersion(
        designs.saveDraft(
            IfMatch.require(ifMatch), content, accountId(accessToken), isOperator(accessToken)));
  }

  /**
   * Publishes the draft.
   *
   * @param ifMatch the {@code ETag} from the last read
   * @param accessToken the owner
   * @return the design with its new {@code ETag}
   */
  @PostMapping("/publish")
  @PreAuthorize("hasRole('OWNER')")
  @Operation(operationId = "publishSiteDesign", summary = "Show the draft to visitors")
  @IfMatchResponses
  public ResponseEntity<ManagedSiteDesignResponse> publishSiteDesign(
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    return withVersion(
        designs.publish(IfMatch.require(ifMatch), accountId(accessToken), isOperator(accessToken)));
  }

  /**
   * Makes a private link that opens the storefront with the draft.
   *
   * @return the link's token and when it stops working
   */
  @PostMapping("/preview-links")
  @ResponseStatus(HttpStatus.CREATED)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      operationId = "createSitePreviewLink",
      summary = "Make a private link to the draft that stops working after an hour")
  public SitePreviewLinkResponse createSitePreviewLink() {
    return SitePreviewLinkResponse.of(previews.create(Optional.empty()));
  }

  /**
   * Signs one picture upload for the home page.
   *
   * @param file the file's type and size
   * @return where to send the file
   */
  @PostMapping("/image-uploads")
  @PreAuthorize("hasRole('OWNER')")
  @Operation(operationId = "signSitePictureUpload", summary = "Sign a home page picture upload")
  @ApiResponse(responseCode = "200", description = "OK")
  @SignUploadResponses
  public UploadTicket signSitePictureUpload(@Valid @RequestBody ImageUploadRequest file) {
    return pictures.ticket(file);
  }

  /**
   * Checks an uploaded picture, before it goes into the draft.
   *
   * @param request the upload's id
   * @return the address to put in the draft
   */
  @PostMapping("/images")
  @PreAuthorize("hasRole('OWNER')")
  @Operation(
      operationId = "checkSitePicture",
      summary = "Check an uploaded home page picture and get its address for the draft")
  @ApiResponse(responseCode = "200", description = "OK")
  @AttachUploadResponses
  public SitePictureResponse checkSitePicture(@Valid @RequestBody ImageRequest request) {
    return new SitePictureResponse(pictures.confirm(request.publicId()));
  }

  private static UUID accountId(Jwt accessToken) {
    return UUID.fromString(accessToken.getSubject());
  }

  private static boolean isOperator(Jwt accessToken) {
    return TokenAudience.OPERATOR_ACCESS.isFor(accessToken);
  }

  private static ResponseEntity<ManagedSiteDesignResponse> withVersion(DesignView design) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(design.version()).formattedTag())
        .body(ManagedSiteDesignResponse.forStaff(design));
  }
}
