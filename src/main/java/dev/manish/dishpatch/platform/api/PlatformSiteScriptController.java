package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.SiteScripts;
import dev.manish.dishpatch.platform.application.SiteScripts.ScriptsView;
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
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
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
 * The custom scripts Dishpatch keeps on a restaurant's website (KAN-346). Operators read them;
 * administrators change them, and need an authenticator code entered just now to add, change or
 * switch one on ({@code SecurityConfiguration}). They are part of the website design, so every
 * change needs its {@code ETag} and answers with all the scripts.
 */
@RestController
@RequestMapping(PlatformSiteDesignController.PATH)
@PreAuthorize("hasRole('OPERATOR')")
public class PlatformSiteScriptController {

  private static final String SCRIPTS = "/scripts";
  private static final String SCRIPT = SCRIPTS + "/{scriptId}";
  private static final String NOT_FOUND = "SITE_SCRIPT_NOT_FOUND: the tenant has no such script";

  private final SiteScripts scripts;
  private final TenantDirectory tenants;

  /**
   * Creates the controller.
   *
   * @param scripts the scripts
   * @param tenants opens the chosen tenant
   */
  public PlatformSiteScriptController(SiteScripts scripts, TenantDirectory tenants) {
    this.scripts = scripts;
    this.tenants = tenants;
  }

  /**
   * A tenant's scripts.
   *
   * @param tenantId the tenant
   * @return the scripts and the design's {@code ETag}
   */
  @GetMapping(SCRIPTS)
  @Operation(
      operationId = "listTenantSiteScripts",
      summary = "List the custom scripts on a tenant's website")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-Match"))
  public ResponseEntity<SiteScriptsResponse> listTenantSiteScripts(@PathVariable UUID tenantId) {
    return withVersion(tenants.within(tenantId, scripts::view));
  }

  /**
   * Adds a script.
   *
   * @param tenantId the tenant
   * @param ifMatch the {@code ETag} from the last read
   * @param script the script
   * @param accessToken the operator
   * @return the scripts with the design's new {@code ETag}
   */
  @PostMapping(SCRIPTS)
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(
      operationId = "addTenantSiteScript",
      summary = "Add a custom script to a tenant's website",
      description = "Needs an authenticator code entered just now, and a reason.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "422",
      description = "SITE_SCRIPTS_FULL: the website has the most scripts it can",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<SiteScriptsResponse> addTenantSiteScript(
      @PathVariable UUID tenantId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody SiteScriptRequest script,
      @AuthenticationPrincipal Jwt accessToken) {
    IfMatch precondition = IfMatch.require(ifMatch);
    UUID operatorId = operatorId(accessToken);
    return withVersion(
        tenants.within(tenantId, () -> scripts.add(precondition, script.toInput(), operatorId)));
  }

  /**
   * Changes a script, or switches it on.
   *
   * @param tenantId the tenant
   * @param scriptId the script
   * @param ifMatch the {@code ETag} from the last read
   * @param script the whole script as it should be
   * @param accessToken the operator
   * @return the scripts with the design's new {@code ETag}
   */
  @PutMapping(SCRIPT)
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(
      operationId = "updateTenantSiteScript",
      summary = "Change a custom script on a tenant's website, or switch it on",
      description = "Needs an authenticator code entered just now, and a reason.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "404",
      description = NOT_FOUND,
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<SiteScriptsResponse> updateTenantSiteScript(
      @PathVariable UUID tenantId,
      @PathVariable UUID scriptId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody SiteScriptRequest script,
      @AuthenticationPrincipal Jwt accessToken) {
    IfMatch precondition = IfMatch.require(ifMatch);
    UUID operatorId = operatorId(accessToken);
    return withVersion(
        tenants.within(
            tenantId, () -> scripts.change(precondition, scriptId, script.toInput(), operatorId)));
  }

  /**
   * Switches a script off, which needs no fresh code, so a bad one can be stopped at once.
   *
   * @param tenantId the tenant
   * @param scriptId the script
   * @param ifMatch the {@code ETag} from the last read
   * @param accessToken the operator
   * @return the scripts with the design's new {@code ETag}
   */
  @PostMapping(SCRIPT + "/disable")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(
      operationId = "disableTenantSiteScript",
      summary = "Switch off a custom script on a tenant's website")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "404",
      description = NOT_FOUND,
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<SiteScriptsResponse> disableTenantSiteScript(
      @PathVariable UUID tenantId,
      @PathVariable UUID scriptId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    IfMatch precondition = IfMatch.require(ifMatch);
    UUID operatorId = operatorId(accessToken);
    return withVersion(
        tenants.within(tenantId, () -> scripts.switchOff(precondition, scriptId, operatorId)));
  }

  /**
   * Removes a script. Its saved versions stay in the activity log.
   *
   * @param tenantId the tenant
   * @param scriptId the script
   * @param ifMatch the {@code ETag} from the last read
   * @param accessToken the operator
   * @return an empty 204 with the design's new {@code ETag}
   */
  @DeleteMapping(SCRIPT)
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(
      operationId = "deleteTenantSiteScript",
      summary = "Remove a custom script from a tenant's website")
  @ApiResponse(responseCode = "204", description = "No Content")
  @ApiResponse(
      responseCode = "404",
      description = NOT_FOUND,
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
  public ResponseEntity<Void> deleteTenantSiteScript(
      @PathVariable UUID tenantId,
      @PathVariable UUID scriptId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    IfMatch precondition = IfMatch.require(ifMatch);
    UUID operatorId = operatorId(accessToken);
    long version =
        tenants
            .within(tenantId, () -> scripts.remove(precondition, scriptId, operatorId))
            .version();
    return ResponseEntity.noContent().eTag(IfMatch.etag(version).formattedTag()).build();
  }

  /**
   * A script as it was saved once. An activity entry about a saved script names it as its target.
   *
   * @param tenantId the tenant
   * @param revisionId the saved version
   * @return the script then, and why it was saved
   */
  @GetMapping("/script-revisions/{revisionId}")
  @Operation(
      operationId = "getTenantSiteScriptRevision",
      summary = "Get a custom script as it was saved, from its activity entry",
      description = "The entry's targetId when its targetType is site_script_revision.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = NOT_FOUND,
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public SiteScriptsResponse.Revision getTenantSiteScriptRevision(
      @PathVariable UUID tenantId, @PathVariable UUID revisionId) {
    return SiteScriptsResponse.Revision.of(
        tenants.within(tenantId, () -> scripts.revision(revisionId)));
  }

  private static ResponseEntity<SiteScriptsResponse> withVersion(ScriptsView view) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(view.version()).formattedTag())
        .body(SiteScriptsResponse.of(view));
  }

  private static UUID operatorId(Jwt accessToken) {
    return UUID.fromString(accessToken.getSubject());
  }
}
