package dev.manish.dishpatch.loyalty.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.loyalty.application.LoyaltyRewards;
import dev.manish.dishpatch.loyalty.application.LoyaltyRewards.RewardFilter;
import dev.manish.dishpatch.loyalty.application.LoyaltyRewards.RewardView;
import dev.manish.dishpatch.loyalty.domain.LoyaltyReward;
import dev.manish.dishpatch.loyalty.domain.Reward;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The rewards catalog (KAN-129). Owners and managers read it; only owners change it. Deleting a
 * reward archives it, so past redemptions keep pointing at it, and a restored reward comes back
 * paused. Changes need the {@code ETag} from the last read in {@code If-Match}.
 */
@RestController
@RequestMapping(LoyaltyRewardController.PATH)
public class LoyaltyRewardController {

  /** Where rewards live. */
  static final String PATH = LoyaltySettingsController.PATH + "/rewards";

  private static final SortAllowlist SORTABLE = SortAllowlist.of("displayOrder", "name");

  private static final String ETAG_DESCRIPTION = "Send it back in If-Match";

  private final LoyaltyRewards rewards;

  /**
   * Creates the controller.
   *
   * @param rewards reads and changes rewards
   */
  public LoyaltyRewardController(LoyaltyRewards rewards) {
    this.rewards = rewards;
  }

  /**
   * Lists rewards by display order, with their status and redemptions.
   *
   * @param status the statuses to include; none for every status but archived
   * @param type the types to include; none for every type
   * @param search text the name contains, matched literally and without regard to case
   * @param pageable the page; {@code displayOrder} and {@code name} may be sorted on
   * @return a page of rewards
   */
  @GetMapping
  @PreAuthorize(LoyaltySettingsController.READERS)
  @Operation(operationId = "listLoyaltyRewards", summary = "List the loyalty rewards")
  @ApiResponse(responseCode = "200", description = "OK")
  public PagedModel<RewardResponse> list(
      @Parameter(description = "Statuses to include; none for every status but archived")
          @RequestParam(required = false)
          Set<Reward.Status> status,
      @Parameter(description = "Types to include; none for every type")
          @RequestParam(required = false)
          Set<Reward.Type> type,
      @Parameter(description = "Text the name contains")
          @RequestParam(required = false)
          @Size(max = 100) String search,
      @ParameterObject @PageableDefault(sort = "displayOrder") Pageable pageable) {
    RewardFilter filter =
        new RewardFilter(
            status == null ? Set.of() : status, type == null ? Set.of() : type, search);
    return new PagedModel<>(
        rewards.list(filter, SORTABLE.apply(pageable)).map(RewardResponse::from));
  }

  /**
   * Adds a reward.
   *
   * @param request the reward
   * @return the new reward, with its {@code Location} and {@code ETag}
   */
  @PostMapping
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(operationId = "createLoyaltyReward", summary = "Add a loyalty reward")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = {
        @Header(name = HttpHeaders.LOCATION, description = "The new reward"),
        @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION)
      },
      content = @Content(schema = @Schema(implementation = RewardResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The tier, a location or the item does not exist",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<RewardResponse> create(@Valid @RequestBody RewardRequest request) {
    RewardView created = rewards.create(request.toDetails());
    return ResponseEntity.created(URI.create("%s/%s".formatted(PATH, created.id())))
        .eTag(IfMatch.etag(created.version()).formattedTag())
        .body(RewardResponse.from(created));
  }

  /**
   * Reads a reward with its {@code ETag}, archived or not.
   *
   * @param rewardId the reward
   * @return the reward
   */
  @GetMapping("/{rewardId}")
  @PreAuthorize(LoyaltySettingsController.READERS)
  @Operation(operationId = "getLoyaltyReward", summary = "Read a loyalty reward")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = RewardResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such reward",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<RewardResponse> get(@PathVariable UUID rewardId) {
    return respond(rewards.get(rewardId));
  }

  /**
   * Replaces a reward's details.
   *
   * @param rewardId the reward
   * @param ifMatch the {@code ETag} from the last read
   * @param request the new details
   * @return the changed reward with its new {@code ETag}
   */
  @PutMapping("/{rewardId}")
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(operationId = "updateLoyaltyReward", summary = "Change a loyalty reward")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = RewardResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The reward is archived",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The reward changed since the If-Match version was read",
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
  public ResponseEntity<RewardResponse> update(
      @PathVariable UUID rewardId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody RewardRequest request) {
    return respond(rewards.update(rewardId, IfMatch.require(ifMatch), request.toDetails()));
  }

  /**
   * Archives a reward. Past redemptions keep pointing at it.
   *
   * @param rewardId the reward
   * @param ifMatch the {@code ETag} from the last read
   * @return an empty 204
   */
  @DeleteMapping("/{rewardId}")
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(operationId = "archiveLoyaltyReward", summary = "Archive a loyalty reward")
  @ApiResponse(responseCode = "204", description = "No Content")
  @ApiResponse(
      responseCode = "412",
      description = "The reward changed since the If-Match version was read",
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
  public ResponseEntity<Void> archive(
      @PathVariable UUID rewardId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    rewards.archive(rewardId, IfMatch.require(ifMatch));
    return ResponseEntity.noContent().build();
  }

  /**
   * Brings an archived reward back, paused.
   *
   * @param rewardId the reward
   * @param ifMatch the {@code ETag} from the last read
   * @return the restored reward with its new {@code ETag}
   */
  @PostMapping("/{rewardId}/restore")
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(
      operationId = "restoreLoyaltyReward",
      summary = "Bring an archived loyalty reward back, paused")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = RewardResponse.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The reward changed since the If-Match version was read",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<RewardResponse> restore(
      @PathVariable UUID rewardId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    return respond(rewards.restore(rewardId, IfMatch.require(ifMatch)));
  }

  private static ResponseEntity<RewardResponse> respond(RewardView reward) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(reward.version()).formattedTag())
        .body(RewardResponse.from(reward));
  }

  /**
   * A reward's details. Only the value its type uses is kept: the free item, the amount off, or the
   * percent off with its cap.
   *
   * @param name what members see
   * @param description more for members
   * @param imageUrl an https picture
   * @param type what it gives
   * @param pointsCost the points it costs
   * @param menuItemId for a free item, the item
   * @param amountOff for an amount off, the amount
   * @param percentOff for a percent off, 1 to 100
   * @param maxDiscount for a percent off, the most it takes off
   * @param minSubtotal the subtotal after the coupon an order needs
   * @param minTierId the tier a member needs
   * @param locationIds the locations it is offered at; empty for every location
   * @param startsAt when it is first offered
   * @param endsAt when it stops being offered, after the start
   * @param maxRedemptions how often it can be bought in all
   * @param maxPerMember how often one member can buy it
   * @param active whether it is switched on
   * @param displayOrder where it shows among rewards, lowest first
   */
  public record RewardRequest(
      @NotBlank @Size(max = 100) String name,
      @Size(max = 1000) String description,
      @Size(max = 500) @Pattern(regexp = "https://\\S+") String imageUrl,
      @NotNull Reward.Type type,
      @NotNull @Min(1) @Max(10_000_000) Integer pointsCost,
      UUID menuItemId,
      @Positive @Max(10_000) @Digits(integer = 5, fraction = 2) BigDecimal amountOff,
      @Min(1) @Max(100) Integer percentOff,
      @Positive @Max(10_000) @Digits(integer = 5, fraction = 2) BigDecimal maxDiscount,
      @Min(0) @Max(10_000) @Digits(integer = 5, fraction = 2) BigDecimal minSubtotal,
      UUID minTierId,
      @NotNull @Size(max = 100) Set<@NotNull UUID> locationIds,
      Instant startsAt,
      Instant endsAt,
      @Min(1) @Max(10_000_000) Integer maxRedemptions,
      @Min(1) @Max(1000) Integer maxPerMember,
      @NotNull Boolean active,
      @NotNull @Min(0) @Max(10_000) Integer displayOrder) {

    /** A reward ends after it starts. */
    @JsonIgnore
    @jakarta.validation.constraints.AssertTrue(
        message = "must end after it starts: endsAt must be later than startsAt")
    public boolean isEndAfterStart() {
      return startsAt == null || endsAt == null || endsAt.isAfter(startsAt);
    }

    /** A free item names its item, an amount off its amount, a percent off its percent. */
    @JsonIgnore
    @jakarta.validation.constraints.AssertTrue(
        message = "needs menuItemId, amountOff or percentOff to match its type")
    public boolean hasTheValueOfItsType() {
      if (type == Reward.Type.FREE_ITEM) {
        return menuItemId != null;
      }
      if (type == Reward.Type.AMOUNT_OFF) {
        return amountOff != null;
      }
      return type != Reward.Type.PERCENT_OFF || percentOff != null;
    }

    LoyaltyReward.Details toDetails() {
      return new LoyaltyReward.Details(
          name,
          description,
          imageUrl,
          type,
          pointsCost,
          menuItemId,
          amountOff,
          percentOff,
          maxDiscount,
          minSubtotal,
          minTierId,
          locationIds,
          startsAt,
          endsAt,
          maxRedemptions,
          maxPerMember,
          active,
          displayOrder);
    }
  }

  /**
   * A reward.
   *
   * @param id the reward's id
   * @param name what members see
   * @param description more for members
   * @param imageUrl a picture
   * @param type what it gives
   * @param pointsCost the points it costs
   * @param menuItemId for a free item, the item
   * @param amountOff for an amount off, the amount
   * @param percentOff for a percent off, the percent
   * @param maxDiscount for a percent off, the most it takes off
   * @param minSubtotal the subtotal after the coupon an order needs
   * @param minTierId the tier a member needs
   * @param locationIds the locations it is offered at; empty for every location
   * @param startsAt when it is first offered
   * @param endsAt when it stops being offered
   * @param maxRedemptions how often it can be bought in all
   * @param maxPerMember how often one member can buy it
   * @param active whether it is switched on
   * @param displayOrder where it shows among rewards
   * @param status where it stands now
   * @param redemptionCount its redemptions that were not given back
   * @param archivedAt when it was archived; left out when it is not
   * @param version the version a change must name in {@code If-Match}
   */
  public record RewardResponse(
      UUID id,
      String name,
      String description,
      String imageUrl,
      Reward.Type type,
      int pointsCost,
      UUID menuItemId,
      BigDecimal amountOff,
      Integer percentOff,
      BigDecimal maxDiscount,
      BigDecimal minSubtotal,
      UUID minTierId,
      List<UUID> locationIds,
      Instant startsAt,
      Instant endsAt,
      Integer maxRedemptions,
      Integer maxPerMember,
      boolean active,
      int displayOrder,
      Reward.Status status,
      long redemptionCount,
      Instant archivedAt,
      long version) {

    static RewardResponse from(RewardView reward) {
      LoyaltyReward.Details details = reward.details();
      // skipcq: JAVA-W1035 a record with many fields, not a class of static members
      return new RewardResponse(
          reward.id(),
          details.name(),
          details.description(),
          details.imageUrl(),
          details.type(),
          details.pointsCost(),
          details.menuItemId(),
          details.amountOff(),
          details.percentOff(),
          details.maxDiscount(),
          details.minSubtotal(),
          details.minTierId(),
          details.locationIds().stream().sorted().toList(),
          details.startsAt(),
          details.endsAt(),
          details.maxRedemptions(),
          details.maxPerMember(),
          details.active(),
          details.displayOrder(),
          reward.status(),
          reward.redemptionCount(),
          reward.archivedAt(),
          reward.version());
    }
  }
}
