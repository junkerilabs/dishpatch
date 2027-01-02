package dev.manish.dishpatch.menu.api;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import dev.manish.dishpatch.menu.ModifierRules;
import dev.manish.dishpatch.menu.SpiceLevel;
import dev.manish.dishpatch.menu.api.MenuItemController.ItemResponse;
import dev.manish.dishpatch.menu.application.MenuModifiers;
import dev.manish.dishpatch.menu.application.MenuModifiers.ChoiceChanges;
import dev.manish.dishpatch.menu.application.MenuModifiers.ChoiceDraft;
import dev.manish.dishpatch.menu.application.MenuModifiers.LimitChanges;
import dev.manish.dishpatch.menu.application.MenuModifiers.Limits;
import dev.manish.dishpatch.menu.domain.ModifierChoice;
import dev.manish.dishpatch.menu.domain.ModifierChoiceLocation;
import dev.manish.dishpatch.menu.domain.ModifierGroup;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.ArraySchema;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Modifier groups and choices for owners and managers (KAN-89), and the groups each item offers.
 */
@RestController
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class ModifierGroupController {

  /** Where modifier groups live. */
  static final String PATH = "/api/v1/menu/modifier-groups";

  private static final String GROUP = PATH + "/{groupId}";
  private static final String CHOICE = GROUP + "/choices/{choiceId}";
  private static final int MAX = ModifierRules.CHOICES_MAX;
  private static final String REPEATABLE =
      "Whether a choice may be picked more than once, such as extra cheese twice. Each time counts"
          + " toward the limits and adds its price";
  private static final String SPICE =
      "How many chilis the kitchen's tickets show for the choice, 0 to 3";
  private static final String ETAG_DESCRIPTION = "Send it back in If-Match";
  private static final String LIMITS_INVALID = "The limits cannot be met with the group's choices";

  private final MenuModifiers modifiers;
  private final ManagedLocations managedLocations;
  private final Clock clock;

  /**
   * Creates the controller.
   *
   * @param modifiers reads and changes modifier groups
   * @param managedLocations reads a manager's locations
   * @param clock the time item availability is shown for
   */
  public ModifierGroupController(
      MenuModifiers modifiers, ManagedLocations managedLocations, Clock clock) {
    this.modifiers = modifiers;
    this.managedLocations = managedLocations;
    this.clock = clock;
  }

  /**
   * Lists the groups of a location, or the shared ones.
   *
   * @param accessToken the caller's access token
   * @param locationId the location; leave out for the shared groups
   * @return the groups by name, with their choices
   */
  @GetMapping(PATH)
  @Operation(operationId = "listModifierGroups", summary = "List a location's or the shared groups")
  public List<GroupResponse> list(
      @AuthenticationPrincipal Jwt accessToken, @RequestParam(required = false) UUID locationId) {
    return modifiers.list(staff(accessToken), Optional.ofNullable(locationId)).stream()
        .map(GroupResponse::from)
        .toList();
  }

  /**
   * Adds a group with its first choices.
   *
   * @param accessToken the caller's access token
   * @param request the group
   * @return the new group, with its {@code ETag}
   */
  @PostMapping(PATH)
  @Operation(operationId = "createModifierGroup", summary = "Add a modifier group")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = GroupResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = LIMITS_INVALID,
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<GroupResponse> create(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody CreateGroupRequest request) {
    ModifierGroup group =
        modifiers.create(
            staff(accessToken),
            request.locationId(),
            request.name(),
            new Limits(
                request.minChoices(),
                request.maxChoices(),
                Boolean.TRUE.equals(request.repeatable())),
            request.choices().stream().map(ChoiceRequest::draft).toList());
    return ResponseEntity.created(URI.create("%s/%s".formatted(PATH, group.getId())))
        .eTag(IfMatch.etag(group.getVersion()).formattedTag())
        .body(GroupResponse.from(group));
  }

  /**
   * Renames a group or changes its limits.
   *
   * @param accessToken the caller's access token
   * @param groupId the group
   * @param ifMatch the {@code ETag} from the caller's last read
   * @param request the changes; limits are changed together
   * @return the changed group, with its new {@code ETag}
   */
  @PatchMapping(path = GROUP, consumes = MenuCategoryController.MERGE_PATCH_JSON)
  @Operation(operationId = "updateModifierGroup", summary = "Rename a group or change its limits")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = GroupResponse.class)))
  public ResponseEntity<GroupResponse> update(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID groupId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody GroupPatch request) {
    return respond(
        modifiers.update(
            staff(accessToken),
            groupId,
            IfMatch.require(ifMatch),
            Optional.ofNullable(request.getName()),
            request.limits()));
  }

  /**
   * Archives a group, so no item offers it.
   *
   * @param accessToken the caller's access token
   * @param groupId the group
   * @param ifMatch the {@code ETag} from the caller's last read
   * @return the archived group
   */
  @PostMapping(GROUP + "/archive")
  @Operation(operationId = "archiveModifierGroup", summary = "Archive a modifier group")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = GroupResponse.class)))
  public ResponseEntity<GroupResponse> archive(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID groupId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    return respond(modifiers.archive(staff(accessToken), groupId, IfMatch.require(ifMatch), true));
  }

  /**
   * Brings an archived group back.
   *
   * @param accessToken the caller's access token
   * @param groupId the group
   * @param ifMatch the {@code ETag} from the caller's last read
   * @return the restored group
   */
  @PostMapping(GROUP + "/restore")
  @Operation(operationId = "restoreModifierGroup", summary = "Bring an archived group back")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = GroupResponse.class)))
  public ResponseEntity<GroupResponse> restore(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID groupId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    return respond(modifiers.archive(staff(accessToken), groupId, IfMatch.require(ifMatch), false));
  }

  /**
   * Adds a choice at the end of a group.
   *
   * @param accessToken the caller's access token
   * @param groupId the group
   * @param ifMatch the group's {@code ETag} from the caller's last read
   * @param request the choice
   * @return the changed group
   */
  @PostMapping(GROUP + "/choices")
  @Operation(operationId = "addModifierChoice", summary = "Add a choice to a group")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = GroupResponse.class)))
  public ResponseEntity<GroupResponse> addChoice(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID groupId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody ChoiceRequest request) {
    return respond(
        modifiers.addChoice(
            staff(accessToken), groupId, IfMatch.require(ifMatch), request.draft()));
  }

  /**
   * Changes a choice's name, price, availability or chilis with a JSON Merge Patch.
   *
   * @param accessToken the caller's access token
   * @param groupId the group
   * @param choiceId the choice
   * @param ifMatch the group's {@code ETag} from the caller's last read
   * @param request the changes
   * @return the changed group
   */
  @PatchMapping(path = CHOICE, consumes = MenuCategoryController.MERGE_PATCH_JSON)
  @Operation(operationId = "updateModifierChoice", summary = "Change a choice")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = GroupResponse.class)))
  public ResponseEntity<GroupResponse> changeChoice(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID groupId,
      @PathVariable UUID choiceId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody ChoicePatch request) {
    return respond(
        modifiers.changeChoice(
            staff(accessToken),
            groupId,
            choiceId,
            IfMatch.require(ifMatch),
            new ChoiceChanges(
                Optional.ofNullable(request.getName()),
                Optional.ofNullable(request.getPriceDelta()),
                Optional.ofNullable(request.getAvailable()),
                Optional.ofNullable(request.getSpiceLevel()))));
  }

  /**
   * Archives a choice, as long as the group's limits can still be met without it.
   *
   * @param accessToken the caller's access token
   * @param groupId the group
   * @param choiceId the choice
   * @param ifMatch the group's {@code ETag} from the caller's last read
   * @return the changed group
   */
  @PostMapping(CHOICE + "/archive")
  @Operation(operationId = "archiveModifierChoice", summary = "Archive a choice")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = GroupResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = LIMITS_INVALID,
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<GroupResponse> archiveChoice(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID groupId,
      @PathVariable UUID choiceId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    return respond(
        modifiers.archiveChoice(staff(accessToken), groupId, choiceId, IfMatch.require(ifMatch)));
  }

  /**
   * Lists the locations' own availability for a shared group's choices that the caller may see.
   *
   * @param accessToken the caller's access token
   * @param groupId the shared group
   * @return the rows
   */
  @GetMapping(GROUP + "/locations")
  @Operation(
      operationId = "listModifierChoiceLocations",
      summary = "List the locations' own availability for a shared group's choices")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content =
          @Content(
              array =
                  @ArraySchema(schema = @Schema(implementation = ChoiceLocationResponse.class))))
  @ApiResponse(
      responseCode = "422",
      description = "The group belongs to one location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public List<ChoiceLocationResponse> choiceLocations(
      @AuthenticationPrincipal Jwt accessToken, @PathVariable UUID groupId) {
    return modifiers.choiceLocations(staff(accessToken), groupId).stream()
        .map(ChoiceLocationResponse::from)
        .toList();
  }

  /**
   * Sets a location's own availability for a choice of a shared group.
   *
   * @param accessToken the caller's access token
   * @param groupId the shared group
   * @param choiceId the choice
   * @param locationId the location
   * @param request the availability
   * @return the location's availability
   */
  @PutMapping(CHOICE + "/locations/{locationId}")
  @Operation(
      operationId = "setModifierChoiceLocation",
      summary = "Set a location's own availability for a shared choice")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = ChoiceLocationResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The group belongs to one location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ChoiceLocationResponse setChoiceLocation(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID groupId,
      @PathVariable UUID choiceId,
      @PathVariable UUID locationId,
      @Valid @RequestBody ChoiceLocationRequest request) {
    return ChoiceLocationResponse.from(
        modifiers.setChoiceAvailabilityAt(
            staff(accessToken), groupId, choiceId, locationId, request.available()));
  }

  /**
   * Removes a location's own availability for a shared choice.
   *
   * @param accessToken the caller's access token
   * @param groupId the shared group
   * @param choiceId the choice
   * @param locationId the location
   * @return an empty 204
   */
  @DeleteMapping(CHOICE + "/locations/{locationId}")
  @Operation(
      operationId = "clearModifierChoiceLocation",
      summary = "Use the choice's own availability at a location again")
  @ApiResponse(responseCode = "204", description = "The location uses the choice's own setting")
  public ResponseEntity<Void> clearChoiceLocation(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID groupId,
      @PathVariable UUID choiceId,
      @PathVariable UUID locationId) {
    modifiers.clearChoiceAvailabilityAt(staff(accessToken), groupId, choiceId, locationId);
    return ResponseEntity.noContent().build();
  }

  /**
   * Sets which groups an item offers, in the order shown.
   *
   * @param accessToken the caller's access token
   * @param itemId the item
   * @param ifMatch the item's {@code ETag} from the caller's last read
   * @param request the groups
   * @return the changed item, with its new {@code ETag}
   */
  @PutMapping(MenuItemController.PATH + "/{itemId}/modifier-groups")
  @Operation(operationId = "offerModifierGroups", summary = "Set the groups an item offers")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = ItemResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "A group is archived or belongs to another location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<ItemResponse> offer(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID itemId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody OfferRequest request) {
    var item =
        modifiers.offer(staff(accessToken), itemId, IfMatch.require(ifMatch), request.groupIds());
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(item.getVersion()).formattedTag())
        .body(ItemResponse.from(item, clock.instant()));
  }

  private StaffMember staff(Jwt accessToken) {
    return StaffMember.signedIn(accessToken, managedLocations);
  }

  private static ResponseEntity<GroupResponse> respond(ModifierGroup group) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(group.getVersion()).formattedTag())
        .body(GroupResponse.from(group));
  }

  /**
   * A choice to add.
   *
   * @param name the name customers read
   * @param priceDelta what it adds to the item's price; none for free
   * @param spiceLevel the chilis on the kitchen's tickets; by its name when left out
   */
  public record ChoiceRequest(
      @NotBlank @Size(max = 100) String name,
      @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal priceDelta,
      @Schema(
              description =
                  SPICE
                      + ". Left out, a choice in a group about spice starts with what its name"
                      + " usually stands for, such as 1 for Medium, and any other with 0")
          @Min(0) @Max(SpiceLevel.MAX) Integer spiceLevel) {

    ChoiceDraft draft() {
      return new ChoiceDraft(name, priceDelta, Optional.ofNullable(spiceLevel));
    }
  }

  /**
   * A new group.
   *
   * @param locationId the location, or none for a shared group
   * @param name the name customers read
   * @param minChoices the fewest choices a customer picks
   * @param maxChoices the most, or none for no limit
   * @param repeatable whether a choice may be picked more than once; no when left out
   * @param choices the first choices, in the order shown
   */
  public record CreateGroupRequest(
      UUID locationId,
      @NotBlank @Size(max = 100) String name,
      @NotNull @Min(0) @Max(MAX) Integer minChoices,
      @Min(1) @Max(MAX) Integer maxChoices,
      @Schema(description = REPEATABLE) Boolean repeatable,
      @NotNull @Size(max = MAX) List<@NotNull @Valid ChoiceRequest> choices) {}

  /**
   * Whether customers at a location can pick a choice.
   *
   * @param available true when they can
   */
  public record ChoiceLocationRequest(@NotNull Boolean available) {}

  /**
   * The groups an item offers.
   *
   * @param groupIds the groups, once each, in the order shown
   */
  public record OfferRequest(@NotNull @Size(max = MAX) List<@NotNull UUID> groupIds) {}

  /**
   * A group's name or limits to change. A class rather than a record, so a left-out property is
   * told apart from {@code null}: a {@code null} name or minimum is refused, and a {@code null}
   * maximum removes the limit. A limit left out keeps its value.
   */
  public static final class GroupPatch {

    @Size(max = 100) @Pattern(regexp = "(?s).*\\S.*", message = "must not be blank")
    private String name;

    @Min(0) @Max(MAX) private Integer minChoices;

    @Min(1) @Max(MAX) private Integer maxChoices;

    private Boolean repeatable;

    private boolean maxSent;

    /**
     * The new name.
     *
     * @return the name, or {@code null} when left out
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
     * The new minimum.
     *
     * @return the minimum, or {@code null} when left out
     */
    public Integer getMinChoices() {
      return minChoices;
    }

    /**
     * Sets the new minimum; {@code null} is refused.
     *
     * @param minChoices the minimum
     */
    @JsonSetter(nulls = Nulls.FAIL)
    public void setMinChoices(Integer minChoices) {
      this.minChoices = minChoices;
    }

    /**
     * The new maximum.
     *
     * @return the maximum, or {@code null} when left out or removed
     */
    public Integer getMaxChoices() {
      return maxChoices;
    }

    /**
     * Sets the new maximum; {@code null} removes the limit.
     *
     * @param maxChoices the maximum
     */
    public void setMaxChoices(Integer maxChoices) {
      this.maxChoices = maxChoices;
      this.maxSent = true;
    }

    /**
     * Whether a choice may be picked more than once.
     *
     * @return the new answer, or {@code null} when left out
     */
    @Schema(description = REPEATABLE)
    public Boolean getRepeatable() {
      return repeatable;
    }

    /**
     * Sets whether a choice may be picked more than once; {@code null} is refused.
     *
     * @param repeatable true when it may
     */
    @JsonSetter(nulls = Nulls.FAIL)
    public void setRepeatable(Boolean repeatable) {
      this.repeatable = repeatable;
    }

    LimitChanges limits() {
      return new LimitChanges(
          Optional.ofNullable(minChoices),
          Optional.ofNullable(maxChoices),
          maxSent && maxChoices == null,
          Optional.ofNullable(repeatable));
    }
  }

  /** A choice's parts to change; {@code null} is refused for each. */
  public static final class ChoicePatch {

    @Size(max = 100) @Pattern(regexp = "(?s).*\\S.*", message = "must not be blank")
    private String name;

    @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) private BigDecimal priceDelta;

    private Boolean available;

    @Min(0) @Max(SpiceLevel.MAX) private Integer spiceLevel;

    /**
     * The new name.
     *
     * @return the name, or {@code null} when left out
     */
    public String getName() {
      return name;
    }

    /**
     * Sets the new name.
     *
     * @param name the name
     */
    @JsonSetter(nulls = Nulls.FAIL)
    public void setName(String name) {
      this.name = name;
    }

    /**
     * The new price.
     *
     * @return the price, or {@code null} when left out
     */
    public BigDecimal getPriceDelta() {
      return priceDelta;
    }

    /**
     * Sets the new price.
     *
     * @param priceDelta the price
     */
    @JsonSetter(nulls = Nulls.FAIL)
    public void setPriceDelta(BigDecimal priceDelta) {
      this.priceDelta = priceDelta;
    }

    /**
     * The new availability.
     *
     * @return the availability, or {@code null} when left out
     */
    public Boolean getAvailable() {
      return available;
    }

    /**
     * Sets the new availability.
     *
     * @param available whether customers can pick it
     */
    @JsonSetter(nulls = Nulls.FAIL)
    public void setAvailable(Boolean available) {
      this.available = available;
    }

    /**
     * The new chilis.
     *
     * @return the chilis, 0 to 3, or {@code null} when left out
     */
    @Schema(description = SPICE)
    public Integer getSpiceLevel() {
      return spiceLevel;
    }

    /**
     * Sets the new chilis.
     *
     * @param spiceLevel the chilis, 0 to 3
     */
    @JsonSetter(nulls = Nulls.FAIL)
    public void setSpiceLevel(Integer spiceLevel) {
      this.spiceLevel = spiceLevel;
    }
  }

  /**
   * A modifier choice.
   *
   * @param id the choice id
   * @param name the name customers read
   * @param priceDelta what it adds to the item's price
   * @param available whether customers can pick it
   * @param position its place in the group from 0, or {@code null} when archived
   * @param archived whether it is off the menu
   * @param spiceLevel the chilis on the kitchen's tickets, 0 to 3
   */
  public record ChoiceResponse(
      UUID id,
      String name,
      BigDecimal priceDelta,
      boolean available,
      Integer position,
      boolean archived,
      @Schema(description = SPICE) int spiceLevel) {

    static ChoiceResponse from(ModifierChoice choice) {
      return new ChoiceResponse(
          choice.getId(),
          choice.getName(),
          choice.getPriceDelta(),
          choice.isAvailable(),
          choice.getSortOrder().orElse(null),
          choice.isArchived(),
          choice.getSpiceLevel());
    }
  }

  /**
   * A modifier group.
   *
   * @param id the group id
   * @param locationId the location, or {@code null} for a shared group
   * @param name the name customers read
   * @param minChoices the fewest choices a customer picks
   * @param maxChoices the most, or {@code null} for no limit
   * @param repeatable whether a choice may be picked more than once, each time counted
   * @param archived whether it is off the menu
   * @param choices the choices, archived ones included
   * @param version the version to send in {@code If-Match}
   */
  public record GroupResponse(
      UUID id,
      UUID locationId,
      String name,
      int minChoices,
      Integer maxChoices,
      @Schema(description = REPEATABLE) boolean repeatable,
      boolean archived,
      List<ChoiceResponse> choices,
      long version) {

    static GroupResponse from(ModifierGroup group) {
      // skipcq: JAVA-W1035 a record with nine fields, not a class of static members
      return new GroupResponse(
          group.getId(),
          group.getLocationId().orElse(null),
          group.getName(),
          group.getMinChoices(),
          group.getMaxChoices().isPresent() ? group.getMaxChoices().getAsInt() : null,
          group.isRepeatable(),
          group.isArchived(),
          group.getChoices().stream().map(ChoiceResponse::from).toList(),
          group.getVersion());
    }
  }

  /**
   * A location's own availability for a shared choice.
   *
   * @param choiceId the choice
   * @param locationId the location
   * @param available whether customers at the location can pick it
   */
  public record ChoiceLocationResponse(UUID choiceId, UUID locationId, boolean available) {

    static ChoiceLocationResponse from(ModifierChoiceLocation row) {
      return new ChoiceLocationResponse(row.getChoiceId(), row.getLocationId(), row.isAvailable());
    }
  }
}
