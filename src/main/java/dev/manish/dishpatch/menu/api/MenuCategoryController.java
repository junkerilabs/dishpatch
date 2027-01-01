package dev.manish.dishpatch.menu.api;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import dev.manish.dishpatch.menu.KitchenColor;
import dev.manish.dishpatch.menu.KitchenIcon;
import dev.manish.dishpatch.menu.KitchenMark;
import dev.manish.dishpatch.menu.application.MenuCategories;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.OfferedFor;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Menu categories for owners and managers (KAN-87). A category without a location is on the menu
 * every location shows (BR-010), and only owners change those; managers change their own locations'
 * categories (BR-007).
 */
@RestController
@RequestMapping(MenuCategoryController.PATH)
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class MenuCategoryController {

  /** Where categories live. */
  static final String PATH = "/api/v1/menu/categories";

  /** The JSON Merge Patch media type ADR 0012 sets for {@code PATCH}. */
  static final String MERGE_PATCH_JSON = "application/merge-patch+json";

  private static final String VERSION_HEADER_DESCRIPTION = "Send it back in If-Match";

  private final MenuCategories categories;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param categories reads and changes categories
   * @param managedLocations reads a manager's locations
   */
  public MenuCategoryController(MenuCategories categories, ManagedLocations managedLocations) {
    this.categories = categories;
    this.managedLocations = managedLocations;
  }

  /**
   * Lists the categories of one location's own menu, or of the menu every location shares.
   *
   * @param accessToken the caller's access token
   * @param locationId the location, or none for the shared menu
   * @return active categories by position, then archived ones by name
   */
  @GetMapping
  @Operation(
      operationId = "listMenuCategories",
      summary = "List the categories of a location's menu or of the shared menu")
  public List<CategoryResponse> list(
      @AuthenticationPrincipal Jwt accessToken,
      @Parameter(description = "The location; leave out for the menu every location shares")
          @RequestParam(required = false)
          UUID locationId) {
    return categories.list(staff(accessToken), Optional.ofNullable(locationId)).stream()
        .map(CategoryResponse::from)
        .toList();
  }

  /**
   * Adds a category at the end of its menu.
   *
   * @param accessToken the caller's access token
   * @param request the category
   * @return the new category, with its {@code ETag}
   */
  @PostMapping
  @Operation(operationId = "createMenuCategory", summary = "Add a category at the end of a menu")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = @Header(name = HttpHeaders.ETAG, description = VERSION_HEADER_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = CategoryResponse.class)))
  public ResponseEntity<CategoryResponse> create(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody CreateCategoryRequest request) {
    MenuCategory category =
        categories.create(
            staff(accessToken),
            request.locationId(),
            request.name(),
            Optional.ofNullable(request.description()).orElse(""),
            KitchenMark.of(request.kitchenIcon(), request.kitchenColor(), request.kitchenSlow()));
    return ResponseEntity.created(URI.create("%s/%s".formatted(PATH, category.getId())))
        .eTag(IfMatch.etag(category.getVersion()).formattedTag())
        .body(CategoryResponse.from(category));
  }

  /**
   * Changes a category's name, description, or icon and color in the kitchen with a JSON Merge
   * Patch.
   *
   * @param accessToken the caller's access token
   * @param categoryId the category
   * @param ifMatch the {@code ETag} from the caller's last read
   * @param changes the properties to change
   * @return the changed category, with its new {@code ETag}
   */
  @PatchMapping(path = "/{categoryId}", consumes = MERGE_PATCH_JSON)
  @Operation(
      operationId = "updateMenuCategory",
      summary = "Change a category's name, description or look on kitchen tickets")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = VERSION_HEADER_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = CategoryResponse.class)))
  public ResponseEntity<CategoryResponse> update(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID categoryId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody CategoryChanges changes) {
    return respond(
        categories.update(
            staff(accessToken),
            categoryId,
            IfMatch.require(ifMatch),
            Optional.ofNullable(changes.getName()),
            changes.description(),
            changes::applyTo));
  }

  /**
   * Chooses whether a category's items are for everyday orders, catering or both (KAN-302).
   *
   * @param accessToken the caller's access token
   * @param categoryId the category
   * @param ifMatch the {@code ETag} from the caller's last read
   * @param request the menus
   * @return the changed category, with its new {@code ETag}
   */
  @PutMapping("/{categoryId}/catering")
  @Operation(
      operationId = "setMenuCategoryCatering",
      summary = "Choose whether a category's items are for everyday orders, catering or both",
      description = "An item that chose for itself keeps its own choice.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = VERSION_HEADER_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = CategoryResponse.class)))
  public ResponseEntity<CategoryResponse> setCatering(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID categoryId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody CategoryCateringRequest request) {
    return respond(
        categories.offerFor(
            staff(accessToken), categoryId, IfMatch.require(ifMatch), request.offeredFor()));
  }

  /**
   * Takes a category off its menu. Past orders still name it.
   *
   * @param accessToken the caller's access token
   * @param categoryId the category
   * @param ifMatch the {@code ETag} from the caller's last read
   * @return the archived category, with its new {@code ETag}
   */
  @PostMapping("/{categoryId}/archive")
  @Operation(operationId = "archiveMenuCategory", summary = "Take a category off its menu")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = VERSION_HEADER_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = CategoryResponse.class)))
  public ResponseEntity<CategoryResponse> archive(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID categoryId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    return respond(categories.archive(staff(accessToken), categoryId, IfMatch.require(ifMatch)));
  }

  /**
   * Puts an archived category back at the end of its menu.
   *
   * @param accessToken the caller's access token
   * @param categoryId the category
   * @param ifMatch the {@code ETag} from the caller's last read
   * @return the restored category, with its new {@code ETag}
   */
  @PostMapping("/{categoryId}/restore")
  @Operation(
      operationId = "restoreMenuCategory",
      summary = "Put an archived category back at the end of its menu")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = VERSION_HEADER_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = CategoryResponse.class)))
  public ResponseEntity<CategoryResponse> restore(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID categoryId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    return respond(categories.restore(staff(accessToken), categoryId, IfMatch.require(ifMatch)));
  }

  /**
   * Puts every active category of a menu in a new order, in one transaction.
   *
   * @param accessToken the caller's access token
   * @param request the menu and its categories in the new order
   * @return an empty 204
   */
  @PutMapping("/order")
  @Operation(
      operationId = "reorderMenuCategories",
      summary = "Put a menu's categories in a new order")
  @ApiResponse(responseCode = "204", description = "The categories are in the new order")
  @ApiResponse(
      responseCode = "409",
      description = "The list is not every active category of the menu once",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> reorder(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody ReorderRequest request) {
    categories.reorder(staff(accessToken), request.locationId(), request.categoryIds());
    return ResponseEntity.noContent().build();
  }

  /**
   * The caller, with the locations they work at.
   *
   * @param accessToken the caller's access token
   * @return the caller
   */
  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  /**
   * Answers with a category and its version as the ETag.
   *
   * @param category the category
   * @return the response
   */
  private static ResponseEntity<CategoryResponse> respond(MenuCategory category) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(category.getVersion()).formattedTag())
        .body(CategoryResponse.from(category));
  }

  /**
   * A new category.
   *
   * @param locationId the location, or none for the menu every location shares
   * @param name the name customers read
   * @param description the text under it
   * @param kitchenIcon the icon of its dishes on the kitchen's tickets; left out for none
   * @param kitchenColor their color there; left out for none
   * @param kitchenSlow whether they take longer than most; no when left out
   */
  public record CreateCategoryRequest(
      UUID locationId,
      @NotBlank @Size(max = 100) String name,
      @Size(max = 500) String description,
      KitchenIcon kitchenIcon,
      KitchenColor kitchenColor,
      Boolean kitchenSlow) {}

  /**
   * A menu's categories in a new order.
   *
   * @param locationId the location, or none for the menu every location shares
   * @param categoryIds every active category of the menu, once each
   */
  public record ReorderRequest(
      UUID locationId, @NotNull @Size(max = 500) List<@NotNull UUID> categoryIds) {}

  /**
   * The properties of a category that a JSON Merge Patch may change. A class rather than a record,
   * so a property left out is told apart from one set to {@code null}: a {@code null} name is
   * refused, and a {@code null} description, icon or color removes it.
   */
  public static final class CategoryChanges extends KitchenMarkPatch {

    @Size(max = 100) @Pattern(regexp = "(?s).*\\S.*", message = "must not be blank")
    private String name;

    @Size(max = 500) private String description;

    private boolean descriptionSent;

    /**
     * The new name.
     *
     * @return the name, or {@code null} when the patch leaves it out
     */
    public String getName() {
      return name;
    }

    /**
     * Sets the new name from the patch.
     *
     * @param name the name; {@code null} is refused
     */
    @JsonSetter(nulls = Nulls.FAIL)
    public void setName(String name) {
      this.name = name;
    }

    /**
     * The new description as sent.
     *
     * @return the description, or {@code null} when it is left out or removed
     */
    public String getDescription() {
      return description;
    }

    /**
     * Sets the new description from the patch; {@code null} removes it.
     *
     * @param description the description
     */
    public void setDescription(String description) {
      this.description = description;
      this.descriptionSent = true;
    }

    /**
     * The description change for the service.
     *
     * @return empty when the patch leaves it out, an empty string to remove it, or the new text
     */
    Optional<String> description() {
      return descriptionSent
          ? Optional.of(description == null ? "" : description)
          : Optional.empty();
    }
  }

  /**
   * How a category is catered.
   *
   * @param offeredFor the menus its items are on
   */
  public record CategoryCateringRequest(@NotNull OfferedFor offeredFor) {}

  /**
   * A menu category.
   *
   * @param id the category id
   * @param locationId the location, or {@code null} on the menu every location shares
   * @param name the name customers read
   * @param description the text under it, or {@code null}
   * @param offeredFor the menus its items are on, unless an item chose for itself (KAN-302)
   * @param kitchenIcon the icon of its dishes on the kitchen's tickets, or {@code null}
   * @param kitchenColor their color there, or {@code null}
   * @param kitchenSlow whether they take longer than most
   * @param position its place on the menu from 0, or {@code null} when archived
   * @param archived whether it is off the menu
   * @param version the version to send in {@code If-Match}
   */
  public record CategoryResponse(
      UUID id,
      UUID locationId,
      String name,
      String description,
      OfferedFor offeredFor,
      KitchenIcon kitchenIcon,
      KitchenColor kitchenColor,
      Boolean kitchenSlow,
      Integer position,
      boolean archived,
      long version) {

    /**
     * Copies a category for the response.
     *
     * @param category the category
     * @return the response body
     */
    static CategoryResponse from(MenuCategory category) {
      // skipcq: JAVA-W1035 a record with eleven fields, not a class of static members
      return new CategoryResponse(
          category.getId(),
          category.getLocationId().orElse(null),
          category.getName(),
          category.getDescription().orElse(null),
          category.getOfferedFor(),
          category.getKitchenMark().icon().orElse(null),
          category.getKitchenMark().color().orElse(null),
          category.getKitchenMark().slow().orElse(null),
          category.getSortOrder().orElse(null),
          category.isArchived(),
          category.getVersion());
    }
  }
}
