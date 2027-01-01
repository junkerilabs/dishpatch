package dev.manish.dishpatch.menu.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import dev.manish.dishpatch.menu.KitchenColor;
import dev.manish.dishpatch.menu.KitchenIcon;
import dev.manish.dishpatch.menu.KitchenMark;
import dev.manish.dishpatch.menu.application.MenuItemImages;
import dev.manish.dishpatch.menu.application.MenuItems;
import dev.manish.dishpatch.menu.application.MenuItems.ItemChanges;
import dev.manish.dishpatch.menu.application.MenuItems.ItemDraft;
import dev.manish.dishpatch.menu.application.MenuItems.LocationSettings;
import dev.manish.dishpatch.menu.domain.Availability;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.MenuItemLocationOverride;
import dev.manish.dishpatch.menu.domain.OfferedFor;
import dev.manish.dishpatch.shared.media.AttachUploadResponses;
import dev.manish.dishpatch.shared.media.ImageRequest;
import dev.manish.dishpatch.shared.media.ImageUploadRequest;
import dev.manish.dishpatch.shared.media.SignUploadResponses;
import dev.manish.dishpatch.shared.media.UploadTicket;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.IfMatchResponses;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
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
 * Menu items for owners and managers (KAN-88): details, prices, availability and order, and each
 * location's own price and availability for an item on the shared menu.
 */
@RestController
@RequestMapping(MenuItemController.PATH)
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class MenuItemController {

  /** Where items live. */
  static final String PATH = "/api/v1/menu/items";

  private static final String ETAG_DESCRIPTION = "Send it back in If-Match";

  private final MenuItems items;
  private final MenuItemImages images;
  private final ManagedLocations managedLocations;
  private final Clock clock;

  /**
   * Creates the controller.
   *
   * @param items reads and changes items
   * @param images signs and attaches uploaded pictures
   * @param managedLocations reads a manager's locations
   * @param clock the time a sold-out item is checked against
   */
  public MenuItemController(
      MenuItems items, MenuItemImages images, ManagedLocations managedLocations, Clock clock) {
    this.items = items;
    this.images = images;
    this.managedLocations = managedLocations;
    this.clock = clock;
  }

  /**
   * Lists a category's items.
   *
   * @param accessToken the caller's access token
   * @param categoryId the category
   * @return active items by position, then archived ones by name
   */
  @GetMapping
  @Operation(operationId = "listMenuItems", summary = "List a category's items")
  public List<ItemResponse> list(
      @AuthenticationPrincipal Jwt accessToken, @RequestParam UUID categoryId) {
    Instant now = clock.instant();
    return items.list(staff(accessToken), categoryId).stream()
        .map(item -> ItemResponse.from(item, now))
        .toList();
  }

  /**
   * Adds an item at the end of its category.
   *
   * @param accessToken the caller's access token
   * @param request the item
   * @return the new item, with its {@code ETag}
   */
  @PostMapping
  @Operation(operationId = "createMenuItem", summary = "Add an item at the end of a category")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = ItemResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The category belongs to another location, or is archived",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<ItemResponse> create(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody CreateItemRequest request) {
    MenuItem item =
        items.create(
            staff(accessToken),
            new ItemDraft(
                request.categoryId(),
                request.locationId(),
                request.name(),
                request.description(),
                request.price(),
                request.tags(),
                request.imageUrl(),
                KitchenMark.of(
                    request.kitchenIcon(), request.kitchenColor(), request.kitchenSlow())));
    return ResponseEntity.created(URI.create("%s/%s".formatted(PATH, item.getId())))
        .eTag(IfMatch.etag(item.getVersion()).formattedTag())
        .body(ItemResponse.from(item, clock.instant()));
  }

  /**
   * Changes an item's details with a JSON Merge Patch.
   *
   * @param accessToken the caller's access token
   * @param itemId the item
   * @param ifMatch the {@code ETag} from the caller's last read
   * @param changes the properties to change
   * @return the changed item, with its new {@code ETag}
   */
  @PatchMapping(path = "/{itemId}", consumes = MenuCategoryController.MERGE_PATCH_JSON)
  @Operation(
      operationId = "updateMenuItem",
      summary = "Change an item's details, price or look on kitchen tickets")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = ItemResponse.class)))
  public ResponseEntity<ItemResponse> update(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID itemId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody ItemPatch changes) {
    return respond(
        items.update(staff(accessToken), itemId, IfMatch.require(ifMatch), changes.toChanges()));
  }

  /**
   * Sets whether an item can be ordered.
   *
   * @param accessToken the caller's access token
   * @param itemId the item
   * @param ifMatch the {@code ETag} from the caller's last read
   * @param request the availability
   * @return the changed item, with its new {@code ETag}
   */
  @PutMapping("/{itemId}/availability")
  @Operation(
      operationId = "setMenuItemAvailability",
      summary = "Mark an item available, hidden or sold out")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = ItemResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "A sold-out time without sold out, or one already past",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<ItemResponse> setAvailability(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID itemId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody AvailabilityRequest request) {
    return respond(
        items.setAvailability(
            staff(accessToken),
            itemId,
            IfMatch.require(ifMatch),
            request.availability(),
            request.soldOutUntil()));
  }

  /**
   * Signs one picture upload for an item.
   *
   * @param accessToken the caller's access token
   * @param itemId the item
   * @param file the file's type and size
   * @return where to send the file
   */
  @PostMapping("/{itemId}/image-uploads")
  @Operation(operationId = "signMenuItemImageUpload", summary = "Sign a picture upload for an item")
  @ApiResponse(responseCode = "200", description = "OK")
  @SignUploadResponses
  public UploadTicket signMenuItemImageUpload(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID itemId,
      @Valid @RequestBody ImageUploadRequest file) {
    return images.ticket(staff(accessToken), itemId, file);
  }

  /**
   * Shows an uploaded picture on an item. Changing the item's {@code imageUrl} to {@code null}
   * removes it again.
   *
   * @param accessToken the caller's access token
   * @param itemId the item
   * @param ifMatch the {@code ETag} from the caller's last read
   * @param request the upload's id
   * @return the changed item, with its new {@code ETag}
   */
  @PutMapping("/{itemId}/image")
  @Operation(operationId = "setMenuItemImage", summary = "Show an uploaded picture on an item")
  @IfMatchResponses
  @AttachUploadResponses
  public ResponseEntity<ItemResponse> setMenuItemImage(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID itemId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody ImageRequest request) {
    return respond(
        images.attach(staff(accessToken), itemId, IfMatch.require(ifMatch), request.publicId()));
  }

  /**
   * Chooses whether an item is for everyday orders, catering or both, and how many of it a catering
   * order may ask for (KAN-302).
   *
   * @param accessToken the caller's access token
   * @param itemId the item
   * @param ifMatch the {@code ETag} from the caller's last read
   * @param request the choice; a missing part follows the category or has no limit of its own
   * @return the changed item, with its new {@code ETag}
   */
  @PutMapping("/{itemId}/catering")
  @Operation(
      operationId = "setMenuItemCatering",
      summary = "Choose whether an item is for everyday orders, catering or both")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = ItemResponse.class)))
  public ResponseEntity<ItemResponse> setCatering(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID itemId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody ItemCateringRequest request) {
    return respond(
        items.cater(
            staff(accessToken),
            itemId,
            IfMatch.require(ifMatch),
            request.offeredFor(),
            request.minQuantity(),
            request.maxQuantity()));
  }

  /**
   * Takes an item off the menu. Past orders keep their own copy of it.
   *
   * @param accessToken the caller's access token
   * @param itemId the item
   * @param ifMatch the {@code ETag} from the caller's last read
   * @return the archived item, with its new {@code ETag}
   */
  @PostMapping("/{itemId}/archive")
  @Operation(operationId = "archiveMenuItem", summary = "Take an item off the menu")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = ItemResponse.class)))
  public ResponseEntity<ItemResponse> archive(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID itemId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    return respond(items.archive(staff(accessToken), itemId, IfMatch.require(ifMatch)));
  }

  /**
   * Puts an archived item back at the end of its category.
   *
   * @param accessToken the caller's access token
   * @param itemId the item
   * @param ifMatch the {@code ETag} from the caller's last read
   * @return the restored item, with its new {@code ETag}
   */
  @PostMapping("/{itemId}/restore")
  @Operation(
      operationId = "restoreMenuItem",
      summary = "Put an archived item back at the end of its category")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = ItemResponse.class)))
  public ResponseEntity<ItemResponse> restore(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID itemId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    return respond(items.restore(staff(accessToken), itemId, IfMatch.require(ifMatch)));
  }

  /**
   * Puts every active item of a category in a new order, in one transaction.
   *
   * @param accessToken the caller's access token
   * @param request the category and its items in the new order
   * @return an empty 204
   */
  @PutMapping("/order")
  @Operation(operationId = "reorderMenuItems", summary = "Put a category's items in a new order")
  @ApiResponse(responseCode = "204", description = "The items are in the new order")
  @ApiResponse(
      responseCode = "409",
      description = "The list is not every active item of the category once",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> reorder(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody ReorderItemsRequest request) {
    items.reorder(staff(accessToken), request.categoryId(), request.itemIds());
    return ResponseEntity.noContent().build();
  }

  /**
   * Lists the locations' own price and availability for a shared item: every location's for an
   * owner, their own for a manager.
   *
   * @param accessToken the caller's access token
   * @param itemId the shared item
   * @return the settings, by location
   */
  @GetMapping("/{itemId}/locations")
  @Operation(
      operationId = "listMenuItemLocationSettings",
      summary = "List the locations' own price and availability for a shared item")
  public List<LocationSettingsResponse> locationSettings(
      @AuthenticationPrincipal Jwt accessToken, @PathVariable UUID itemId) {
    Instant now = clock.instant();
    return items.locationSettings(staff(accessToken), itemId).stream()
        .map(override -> LocationSettingsResponse.from(override, now))
        .toList();
  }

  /**
   * Sets one location's own price and availability for a shared item, replacing what it had.
   *
   * @param accessToken the caller's access token
   * @param itemId the shared item
   * @param locationId the location
   * @param request the price and availability; a missing part uses the item's own
   * @return the location's settings
   */
  @PutMapping("/{itemId}/locations/{locationId}")
  @Operation(
      operationId = "setMenuItemLocationSettings",
      summary = "Set a location's own price and availability for a shared item")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = LocationSettingsResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The item belongs to one location, or the sold-out time is not valid",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public LocationSettingsResponse setLocationSettings(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID itemId,
      @PathVariable UUID locationId,
      @Valid @RequestBody LocationSettingsRequest request) {
    return LocationSettingsResponse.from(
        items.setLocationSettings(
            staff(accessToken),
            itemId,
            locationId,
            new LocationSettings(request.price(), request.availability(), request.soldOutUntil())),
        clock.instant());
  }

  /**
   * Removes a location's own settings for a shared item, so it uses the item's own again.
   *
   * @param accessToken the caller's access token
   * @param itemId the shared item
   * @param locationId the location
   * @return an empty 204
   */
  @DeleteMapping("/{itemId}/locations/{locationId}")
  @Operation(
      operationId = "clearMenuItemLocationSettings",
      summary = "Use the item's own price and availability at a location again")
  @ApiResponse(responseCode = "204", description = "The location uses the item's own settings")
  public ResponseEntity<Void> clearLocationSettings(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID itemId,
      @PathVariable UUID locationId) {
    items.clearLocationSettings(staff(accessToken), itemId, locationId);
    return ResponseEntity.noContent().build();
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  private ResponseEntity<ItemResponse> respond(MenuItem item) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(item.getVersion()).formattedTag())
        .body(ItemResponse.from(item, clock.instant()));
  }

  /**
   * A new item.
   *
   * @param categoryId the category it shows in
   * @param locationId the location it belongs to, or none for the shared menu
   * @param name the name customers read
   * @param description the text under it
   * @param price its price
   * @param tags search tags
   * @param imageUrl an https picture
   * @param kitchenIcon its icon on the kitchen's tickets; left out, it follows its category
   * @param kitchenColor its color there; left out, it follows its category
   * @param kitchenSlow whether it takes longer than most; left out, it follows its category
   */
  public record CreateItemRequest(
      @NotNull UUID categoryId,
      UUID locationId,
      @NotBlank @Size(max = 150) String name,
      @Size(max = 1000) String description,
      @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal price,
      @Size(max = 20) List<@NotBlank @Size(max = 50) String> tags,
      @Size(max = 2048) @Pattern(regexp = "https://\\S+") String imageUrl,
      KitchenIcon kitchenIcon,
      KitchenColor kitchenColor,
      Boolean kitchenSlow) {}

  /**
   * Whether an item can be ordered.
   *
   * @param availability available, hidden or sold out
   * @param soldOutUntil when a sold-out item comes back by itself; none for not until marked
   *     available
   */
  public record AvailabilityRequest(@NotNull Availability availability, Instant soldOutUntil) {}

  /**
   * A category's items in a new order.
   *
   * @param categoryId the category
   * @param itemIds every active item of the category, once each
   */
  public record ReorderItemsRequest(
      @NotNull UUID categoryId, @NotNull @Size(max = 500) List<@NotNull UUID> itemIds) {}

  /**
   * A location's own price and availability for a shared item; a missing part uses the item's own.
   *
   * @param price the location's price
   * @param availability the location's availability
   * @param soldOutUntil when a sold-out item comes back at the location by itself
   */
  public record LocationSettingsRequest(
      @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal price,
      Availability availability,
      Instant soldOutUntil) {}

  /**
   * The properties of an item that a JSON Merge Patch may change. A class rather than a record, so
   * a property left out is told apart from one set to {@code null}: a {@code null} name, price or
   * tags is refused, and a {@code null} description, image, icon or color removes it.
   */
  public static final class ItemPatch extends KitchenMarkPatch {

    @Size(max = 150) @Pattern(regexp = "(?s).*\\S.*", message = "must not be blank")
    private String name;

    @Size(max = 1000) private String description;

    @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) private BigDecimal price;

    @Size(max = 20) private List<@NotBlank @Size(max = 50) String> tags;

    @Size(max = 2048) @Pattern(regexp = "https://\\S+") private String imageUrl;

    private boolean descriptionSent;
    private boolean imageUrlSent;

    /**
     * The new name.
     *
     * @return the name, or {@code null} when the patch leaves it out
     */
    public String getName() {
      return name;
    }

    /**
     * Sets the new name; {@code null} is refused.
     *
     * @param name the name
     */
    @JsonSetter(nulls = Nulls.FAIL)
    public void setName(String name) {
      this.name = name;
    }

    /**
     * The new description as sent.
     *
     * @return the description, or {@code null} when left out or removed
     */
    public String getDescription() {
      return description;
    }

    /**
     * Sets the new description; {@code null} removes it.
     *
     * @param description the description
     */
    public void setDescription(String description) {
      this.description = description;
      this.descriptionSent = true;
    }

    /**
     * The new price.
     *
     * @return the price, or {@code null} when the patch leaves it out
     */
    public BigDecimal getPrice() {
      return price;
    }

    /**
     * Sets the new price; {@code null} is refused.
     *
     * @param price the price
     */
    @JsonSetter(nulls = Nulls.FAIL)
    public void setPrice(BigDecimal price) {
      this.price = price;
    }

    /**
     * The new tags.
     *
     * @return the tags, or {@code null} when the patch leaves them out
     */
    public List<String> getTags() {
      return tags;
    }

    /**
     * Sets the new tags, replacing the old ones; {@code null} is refused.
     *
     * @param tags the tags
     */
    @JsonSetter(nulls = Nulls.FAIL)
    public void setTags(List<String> tags) {
      this.tags = tags;
    }

    /**
     * The new picture as sent.
     *
     * @return the picture, or {@code null} when left out or removed
     */
    public String getImageUrl() {
      return imageUrl;
    }

    /**
     * Sets the new picture; {@code null} removes it.
     *
     * @param imageUrl the https picture
     */
    public void setImageUrl(String imageUrl) {
      this.imageUrl = imageUrl;
      this.imageUrlSent = true;
    }

    ItemChanges toChanges() {
      return new ItemChanges(
          Optional.ofNullable(name),
          sent(descriptionSent, description),
          Optional.ofNullable(price),
          Optional.ofNullable(tags),
          sent(imageUrlSent, imageUrl),
          this::applyTo);
    }

    private static Optional<String> sent(boolean wasSent, String value) {
      return wasSent ? Optional.of(value == null ? "" : value) : Optional.empty();
    }
  }

  /**
   * How an item is catered.
   *
   * @param offeredFor the menus it is on; left out, it follows its category
   * @param minQuantity the fewest in a catering order; left out, one
   * @param maxQuantity the most in a catering order; left out, 500
   */
  public record ItemCateringRequest(
      OfferedFor offeredFor,
      @Min(1) @Max(MenuItem.MAX_CATERING_QUANTITY) Integer minQuantity,
      @Min(1) @Max(MenuItem.MAX_CATERING_QUANTITY) Integer maxQuantity) {

    /** The fewest is no more than the most. */
    @JsonIgnore
    @jakarta.validation.constraints.AssertTrue(
        message = "minQuantity must not be above maxQuantity")
    public boolean isQuantityRangeInOrder() {
      return minQuantity == null || maxQuantity == null || minQuantity <= maxQuantity;
    }
  }

  /**
   * A menu item.
   *
   * @param id the item id
   * @param categoryId the category it shows in
   * @param locationId the location it belongs to, or {@code null} on the shared menu
   * @param name the name customers read
   * @param description the text under it, or {@code null}
   * @param price its price
   * @param tags search tags
   * @param imageUrl its picture, or {@code null}
   * @param availability whether it can be ordered now; a sold-out time that has passed reads as
   *     available
   * @param soldOutUntil when a sold-out item comes back by itself, or {@code null}
   * @param offeredFor the menus it is on, or {@code null} when it follows its category (KAN-302)
   * @param kitchenIcon its icon on the kitchen's tickets, or {@code null} when it follows its
   *     category
   * @param kitchenColor its color there, or {@code null} when it follows its category
   * @param kitchenSlow whether it takes longer than most, or {@code null} when it follows its
   *     category
   * @param cateringMinQuantity the fewest in a catering order, or {@code null} for one
   * @param cateringMaxQuantity the most in a catering order, or {@code null} for no own limit
   * @param position its place in the category from 0, or {@code null} when archived
   * @param archived whether it is off the menu
   * @param version the version to send in {@code If-Match}
   */
  public record ItemResponse(
      UUID id,
      UUID categoryId,
      UUID locationId,
      String name,
      String description,
      BigDecimal price,
      List<String> tags,
      String imageUrl,
      Availability availability,
      Instant soldOutUntil,
      OfferedFor offeredFor,
      KitchenIcon kitchenIcon,
      KitchenColor kitchenColor,
      Boolean kitchenSlow,
      Integer cateringMinQuantity,
      Integer cateringMaxQuantity,
      Integer position,
      boolean archived,
      long version) {

    static ItemResponse from(MenuItem item, Instant now) {
      Availability current = item.availabilityAt(now);
      // skipcq: JAVA-W1035 a record with many fields, not a class of static members
      return new ItemResponse(
          item.getId(),
          item.getCategoryId(),
          item.getLocationId().orElse(null),
          item.getName(),
          item.getDescription().orElse(null),
          item.getPrice(),
          item.getTags(),
          item.getImageUrl().orElse(null),
          current,
          current == Availability.SOLD_OUT ? item.getSoldOutUntil().orElse(null) : null,
          item.getOfferedFor().orElse(null),
          item.getKitchenMark().icon().orElse(null),
          item.getKitchenMark().color().orElse(null),
          item.getKitchenMark().slow().orElse(null),
          item.getCateringMinQuantity().orElse(null),
          item.getCateringMaxQuantity().orElse(null),
          item.getSortOrder().orElse(null),
          item.isArchived(),
          item.getVersion());
    }
  }

  /**
   * A location's own price and availability for a shared item.
   *
   * @param itemId the shared item
   * @param locationId the location
   * @param price the location's price, or {@code null} for the item's own
   * @param availability the location's availability, or {@code null} for the item's own; a sold-out
   *     time that has passed reads as available
   * @param soldOutUntil when the item comes back at the location by itself, or {@code null}
   */
  public record LocationSettingsResponse(
      UUID itemId,
      UUID locationId,
      BigDecimal price,
      Availability availability,
      Instant soldOutUntil) {

    static LocationSettingsResponse from(MenuItemLocationOverride override, Instant now) {
      Availability stored = override.getAvailability().orElse(null);
      boolean comeBack =
          stored == Availability.SOLD_OUT
              && override.getSoldOutUntil().map(until -> !now.isBefore(until)).orElse(false);
      Availability current = comeBack ? Availability.AVAILABLE : stored;
      return new LocationSettingsResponse(
          override.getItemId(),
          override.getLocationId(),
          override.getPrice().orElse(null),
          current,
          current == Availability.SOLD_OUT ? override.getSoldOutUntil().orElse(null) : null);
    }
  }
}
