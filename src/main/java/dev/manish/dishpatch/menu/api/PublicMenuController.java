package dev.manish.dishpatch.menu.api;

import dev.manish.dishpatch.menu.application.PublicMenus;
import dev.manish.dishpatch.menu.application.PublicMenus.Menu;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;

/**
 * A location's menu for the storefront (KAN-86), open to anyone. The whole menu carries an entity
 * tag from the menu's revisions, so a browser that already has it gets 304 without the menu being
 * read again.
 */
@RestController
public class PublicMenuController {

  private final PublicMenus menus;

  /**
   * Creates the controller.
   *
   * @param menus reads menus
   */
  public PublicMenuController(PublicMenus menus) {
    this.menus = menus;
  }

  /**
   * The location's menu: categories with their items, each item's groups of choices, and prices and
   * availability at the location. With {@code search}, only the items whose names hold every word,
   * or that carry the text as a tag.
   *
   * @param locationId the location
   * @param search words to look for, or a tag
   * @param request the request, for its {@code If-None-Match} header
   * @return the menu with its entity tag, or 304 when the caller has it already
   */
  @GetMapping("/api/v1/locations/{locationId}/menu")
  @PermitAll
  @Operation(operationId = "getPublicMenu", summary = "Read a location's menu as customers see it")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers =
          @Header(
              name = HttpHeaders.ETAG,
              description = "The menu's version; send it back in If-None-Match"),
      content = @Content(schema = @Schema(implementation = PublicMenuResponse.class)))
  @ApiResponse(responseCode = "304", description = "The menu has not changed since that version")
  public ResponseEntity<PublicMenuResponse> getPublicMenu(
      @PathVariable UUID locationId,
      @Parameter(description = "Words to find in item names, or a tag")
          @RequestParam(required = false)
          @Size(max = PublicMenus.MAX_SEARCH) String search,
      WebRequest request) {
    if (search != null) {
      return ResponseEntity.ok()
          .cacheControl(CacheControl.noCache())
          .body(PublicMenuResponse.of(locationId, menus.search(locationId, search)));
    }
    String etag = "\"" + menus.version(locationId) + "\"";
    if (request.checkNotModified(etag)) {
      return null;
    }
    Menu menu = menus.menu(locationId);
    return ResponseEntity.ok()
        .eTag("\"" + menu.version() + "\"")
        .cacheControl(CacheControl.noCache())
        .body(PublicMenuResponse.of(locationId, menu));
  }
}
