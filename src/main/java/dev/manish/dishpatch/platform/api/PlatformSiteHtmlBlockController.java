package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.SiteDesigns;
import dev.manish.dishpatch.platform.application.SiteDesigns.HtmlBlockInput;
import dev.manish.dishpatch.shared.tenancy.TenantDirectory;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The HTML blocks Dishpatch puts on a restaurant's home page (KAN-345). Only operator
 * administrators add, change and remove them; {@code PUT .../sections} places and shows them. They
 * are part of the website design, so every change needs its {@code ETag} and answers with the whole
 * design.
 */
@RestController
@RequestMapping(PlatformSiteDesignController.PATH + "/html-blocks")
@PreAuthorize("hasRole('OPERATOR_ADMIN')")
public class PlatformSiteHtmlBlockController {

  private final SiteDesigns designs;
  private final TenantDirectory tenants;

  /**
   * Creates the controller.
   *
   * @param designs the design the blocks belong to
   * @param tenants opens the chosen tenant
   */
  public PlatformSiteHtmlBlockController(SiteDesigns designs, TenantDirectory tenants) {
    this.designs = designs;
    this.tenants = tenants;
  }

  /**
   * Adds a block at the end of the home page, hidden until it is placed.
   *
   * @param tenantId the tenant
   * @param ifMatch the {@code ETag} from the last read
   * @param block the block
   * @param accessToken the operator
   * @return the design with its new {@code ETag}
   */
  @PostMapping
  @Operation(
      operationId = "addTenantSiteHtmlBlock",
      summary = "Add an HTML block to a tenant's home page",
      description =
          "It goes to the end of the page, hidden. Place and show it with PUT .../sections.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "422",
      description =
          "SITE_HTML_BLOCK_EMPTY: nothing in the HTML may be shown. SITE_SECTIONS_FULL: the page"
              + " has no room for another section",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<ManagedSiteDesignResponse> addTenantSiteHtmlBlock(
      @PathVariable UUID tenantId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody SiteHtmlBlockRequest block,
      @AuthenticationPrincipal Jwt accessToken) {
    IfMatch precondition = IfMatch.require(ifMatch);
    UUID operatorId = operatorId(accessToken);
    return PlatformSiteDesignController.withVersion(
        tenants.within(
            tenantId, () -> designs.addHtmlBlock(precondition, input(block), operatorId)));
  }

  /**
   * Changes a block, live at once where it shows.
   *
   * @param tenantId the tenant
   * @param blockId the block
   * @param ifMatch the {@code ETag} from the last read
   * @param block the block's new name, width and HTML
   * @param accessToken the operator
   * @return the design with its new {@code ETag}
   */
  @PutMapping("/{blockId}")
  @Operation(
      operationId = "updateTenantSiteHtmlBlock",
      summary = "Change an HTML block on a tenant's home page, live at once")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "404",
      description = "SITE_HTML_BLOCK_NOT_FOUND: the tenant has no such block",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "SITE_HTML_BLOCK_EMPTY: nothing in the HTML may be shown",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<ManagedSiteDesignResponse> updateTenantSiteHtmlBlock(
      @PathVariable UUID tenantId,
      @PathVariable UUID blockId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody SiteHtmlBlockRequest block,
      @AuthenticationPrincipal Jwt accessToken) {
    IfMatch precondition = IfMatch.require(ifMatch);
    UUID operatorId = operatorId(accessToken);
    return PlatformSiteDesignController.withVersion(
        tenants.within(
            tenantId,
            () -> designs.changeHtmlBlock(precondition, blockId, input(block), operatorId)));
  }

  /**
   * Removes a block from the home page and from the owner's draft.
   *
   * @param tenantId the tenant
   * @param blockId the block
   * @param ifMatch the {@code ETag} from the last read
   * @param accessToken the operator
   * @return an empty 204 with the design's new {@code ETag}
   */
  @DeleteMapping("/{blockId}")
  @Operation(
      operationId = "deleteTenantSiteHtmlBlock",
      summary = "Remove an HTML block from a tenant's home page, live at once")
  @ApiResponse(responseCode = "204", description = "No Content")
  @ApiResponse(
      responseCode = "404",
      description = "SITE_HTML_BLOCK_NOT_FOUND: the tenant has no such block",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The design changed since the If-Match version was read",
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
  public ResponseEntity<Void> deleteTenantSiteHtmlBlock(
      @PathVariable UUID tenantId,
      @PathVariable UUID blockId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    IfMatch precondition = IfMatch.require(ifMatch);
    UUID operatorId = operatorId(accessToken);
    long version =
        tenants
            .within(tenantId, () -> designs.removeHtmlBlock(precondition, blockId, operatorId))
            .version();
    return ResponseEntity.noContent().eTag(IfMatch.etag(version).formattedTag()).build();
  }

  private static HtmlBlockInput input(SiteHtmlBlockRequest block) {
    return new HtmlBlockInput(block.name().strip(), block.width(), block.html());
  }

  private static UUID operatorId(Jwt accessToken) {
    return UUID.fromString(accessToken.getSubject());
  }
}
