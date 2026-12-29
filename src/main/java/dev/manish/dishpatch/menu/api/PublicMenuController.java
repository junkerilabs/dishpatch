package dev.manish.dishpatch.menu.api;

import dev.manish.dishpatch.menu.application.PublicMenu;
import dev.manish.dishpatch.menu.application.PublicMenu.PublicItem;
import dev.manish.dishpatch.menu.application.PublicMenus;
import dev.manish.dishpatch.menu.application.PublicMenus.TaggedMenu;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ETag;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The storefront's menu reads (KAN-86), open to anyone, and the one for staff who take orders. The
 * whole menu carries an {@code ETag} from the menu's revisions, so a repeat request with {@code
 * If-None-Match} gets 304 with no body. Shared caches may keep a response, one copy per tenant, but
 * must check it is current before reusing it, so a sold-out item shows at once.
 */
@RestController
@PermitAll
public class PublicMenuController {

  /** Where a location's menu lives. */
  static final String PATH = "/api/v1/locations/{locationId}/menu";

  /** Where what staff sell there lives. */
  private static final String STAFF_PATH = "/api/v1/locations/{locationId}/staff-menu";

  /** Where its catering menu lives. */
  private static final String CATERING_PATH = "/api/v1/locations/{locationId}/catering-menu";

  /** The header that names the tenant (ADR 0012); responses differ by it. */
  private static final String TENANT_HEADER = "X-Tenant";

  private static final CacheControl REVALIDATE = CacheControl.noCache().cachePublic();

  private final PublicMenus menus;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param menus the public menu reads
   * @param managedLocations reads the locations each person works at
   */
  public PublicMenuController(PublicMenus menus, ManagedLocations managedLocations) {
    this.menus = menus;
    this.managedLocations = managedLocations;
  }

  /**
   * Reads a location's whole menu: categories, items at the location's prices, and the modifier
   * groups and choices they offer.
   *
   * @param locationId the location
   * @return the menu, or 304 when it matches {@code If-None-Match}
   */
  @GetMapping(PATH)
  @Operation(operationId = "getLocationMenu", summary = "Read a location's menu")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-None-Match"))
  @ApiResponse(
      responseCode = "304",
      description = "Not modified since the If-None-Match tag",
      content = @Content)
  @ApiResponse(
      responseCode = "404",
      description = "No such location, or it is archived",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<PublicMenu> getMenu(@PathVariable UUID locationId) {
    return tagged(menus.read(locationId));
  }

  /**
   * Reads the menu a location's catering orders are placed from (KAN-302): the items it caters,
   * with the fewest and most of each. Everyday-only items are left out.
   *
   * @param locationId the location
   * @return the menu, or 304 when it matches {@code If-None-Match}
   */
  @GetMapping(CATERING_PATH)
  @Operation(operationId = "getCateringMenu", summary = "Read a location's catering menu")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-None-Match"))
  @ApiResponse(
      responseCode = "304",
      description = "Not modified since the If-None-Match tag",
      content = @Content)
  @ApiResponse(
      responseCode = "404",
      description = "No such location, or it takes no catering orders",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<PublicMenu> getCateringMenu(@PathVariable UUID locationId) {
    return tagged(menus.readCatering(locationId));
  }

  /**
   * Reads what staff sell at a location (KAN-367): its menu with the items hidden from the website.
   *
   * @param locationId the location
   * @param accessToken the staff member's token
   * @return the menu, or 304 when it matches {@code If-None-Match}
   */
  @GetMapping(STAFF_PATH)
  @PreAuthorize("hasRole('STAFF')")
  @Operation(
      operationId = "getStaffMenu",
      summary = "Read what staff can sell at a location, items hidden from the website included")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "Send it back in If-None-Match"))
  @ApiResponse(
      responseCode = "304",
      description = "Not modified since the If-None-Match tag",
      content = @Content)
  @ApiResponse(
      responseCode = "404",
      description = "The caller works at no such location, or it is archived",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<PublicMenu> getStaffMenu(
      @PathVariable UUID locationId, @AuthenticationPrincipal Jwt accessToken) {
    if (!StaffMember.signedIn(accessToken, managedLocations).worksAt(locationId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
    TaggedMenu menu = menus.readForStaff(locationId);
    return ResponseEntity.ok()
        .eTag(new ETag(menu.tag(), false).formattedTag())
        .cacheControl(CacheControl.noCache().cachePrivate())
        .body(menu.menu());
  }

  /** Spring answers 304 itself when the tag matches If-None-Match. */
  private static ResponseEntity<PublicMenu> tagged(TaggedMenu menu) {
    return ResponseEntity.ok()
        .eTag(new ETag(menu.tag(), false).formattedTag())
        .cacheControl(REVALIDATE)
        .varyBy(TENANT_HEADER)
        .body(menu.menu());
  }

  /**
   * Searches a location's items by the words of their names and tags.
   *
   * @param locationId the location
   * @param q the words typed; each matches the start of a word
   * @return the matching items, best first
   */
  @GetMapping(PATH + "/items")
  @Operation(
      operationId = "searchLocationMenu",
      summary = "Search a location's menu items by name and tag")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "400",
      description = "The search text is missing or too long",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such location, or it is archived",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<List<PublicItem>> searchMenu(
      @PathVariable UUID locationId,
      @Parameter(description = "The words to look for, such as \"chick tikka\"")
          @RequestParam
          @NotBlank @Size(max = 100) String q) {
    return ResponseEntity.ok()
        .cacheControl(REVALIDATE)
        .varyBy(TENANT_HEADER)
        .body(menus.search(locationId, q));
  }
}
