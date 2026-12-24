package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.SiteDesigns;
import dev.manish.dishpatch.platform.application.SitePreviews;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * The website design the storefront draws (KAN-311): the published one, cacheable for a minute with
 * an {@code ETag} like the client configuration, or a draft through a private preview link.
 */
@RestController
@PermitAll
public class SiteDesignController {

  static final String PATH = "/api/v1/site-design";

  private static final CacheControl CACHE =
      CacheControl.maxAge(Duration.ofMinutes(1)).cachePublic();

  private final SiteDesigns designs;
  private final SitePreviews previews;

  /**
   * Creates the controller.
   *
   * @param designs the design
   * @param previews opens preview links
   */
  public SiteDesignController(SiteDesigns designs, SitePreviews previews) {
    this.designs = designs;
    this.previews = previews;
  }

  /**
   * The bound tenant's published design.
   *
   * @return the design; a restaurant nobody designed yet has a safe default
   */
  @GetMapping(PATH)
  @Operation(operationId = "getSiteDesign", summary = "Get the website's published design")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-None-Match"))
  @ApiResponse(
      responseCode = "304",
      description = "Not modified since the ETag in If-None-Match",
      content = @Content)
  public ResponseEntity<SiteDesignResponse> getSiteDesign() {
    return ResponseEntity.ok()
        .cacheControl(CACHE)
        .varyBy(TenantFilter.HEADER)
        .body(SiteDesignResponse.of(designs.view()));
  }

  /**
   * The design behind a private preview link.
   *
   * @param token the token from the link
   * @return the design with the owner's draft, never cached
   */
  @GetMapping(PATH + "/previews/{token}")
  @Operation(
      operationId = "previewSiteDesign",
      summary = "Get a design that is not live yet, by its private preview link")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "The link ran out, is wrong or belongs to another restaurant",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<SiteDesignResponse> previewSiteDesign(@PathVariable String token) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(SiteDesignResponse.of(previews.open(token)));
  }
}
