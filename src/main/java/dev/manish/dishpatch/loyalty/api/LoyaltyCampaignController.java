package dev.manish.dishpatch.loyalty.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.loyalty.application.LoyaltyCampaigns;
import dev.manish.dishpatch.loyalty.application.LoyaltyCampaigns.CampaignFilter;
import dev.manish.dishpatch.loyalty.application.LoyaltyCampaigns.CampaignView;
import dev.manish.dishpatch.loyalty.domain.Campaign;
import dev.manish.dishpatch.loyalty.domain.LoyaltyCampaign;
import dev.manish.dishpatch.shared.security.TokenAudience;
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
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.net.URI;
import java.time.DayOfWeek;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Loyalty campaigns (KAN-131). Owners and managers read them; only owners change them. Campaigns
 * may overlap; the rules engine picks what an order gets (ADR 0018). Deleting a campaign archives
 * it, so the bonuses it paid keep pointing at it, and a restored campaign comes back paused.
 * Changes need the {@code ETag} from the last read in {@code If-Match}.
 */
@RestController
@RequestMapping(LoyaltyCampaignController.PATH)
public class LoyaltyCampaignController {

  /** Where campaigns live. */
  static final String PATH = LoyaltySettingsController.PATH + "/campaigns";

  private static final SortAllowlist SORTABLE = SortAllowlist.of("name", "startsAt");

  private static final String ETAG_DESCRIPTION = "Send it back in If-Match";

  private final LoyaltyCampaigns campaigns;

  /**
   * Creates the controller.
   *
   * @param campaigns reads and changes campaigns
   */
  public LoyaltyCampaignController(LoyaltyCampaigns campaigns) {
    this.campaigns = campaigns;
  }

  /**
   * Lists campaigns by name, with their status and the points they paid.
   *
   * @param status the statuses to include; none for every status but archived
   * @param type the types to include; none for every type
   * @param search text the name contains, matched literally and without regard to case
   * @param pageable the page; {@code name} and {@code startsAt} may be sorted on
   * @return a page of campaigns
   */
  @GetMapping
  @PreAuthorize(LoyaltySettingsController.READERS)
  @Operation(operationId = "listLoyaltyCampaigns", summary = "List the loyalty campaigns")
  @ApiResponse(responseCode = "200", description = "OK")
  public PagedModel<CampaignResponse> list(
      @Parameter(description = "Statuses to include; none for every status but archived")
          @RequestParam(required = false)
          Set<Campaign.Status> status,
      @Parameter(description = "Types to include; none for every type")
          @RequestParam(required = false)
          Set<Campaign.Type> type,
      @Parameter(description = "Text the name contains")
          @RequestParam(required = false)
          @Size(max = 100) String search,
      @ParameterObject @PageableDefault(sort = "name") Pageable pageable) {
    CampaignFilter filter =
        new CampaignFilter(
            status == null ? Set.of() : status, type == null ? Set.of() : type, search);
    return new PagedModel<>(
        campaigns.list(filter, SORTABLE.apply(pageable)).map(CampaignResponse::from));
  }

  /**
   * Adds a campaign.
   *
   * @param accessToken the caller's access token; the campaign records who created it
   * @param request the campaign
   * @return the new campaign, with its {@code Location} and {@code ETag}
   */
  @PostMapping
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(operationId = "createLoyaltyCampaign", summary = "Add a loyalty campaign")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = {
        @Header(name = HttpHeaders.LOCATION, description = "The new campaign"),
        @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION)
      },
      content = @Content(schema = @Schema(implementation = CampaignResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The tier, a location or an item does not exist",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<CampaignResponse> create(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody CampaignRequest request) {
    // An operator is none of the restaurant's users, so the campaign names nobody (KAN-407).
    UUID createdBy =
        TokenAudience.OPERATOR_ACCESS.isFor(accessToken)
            ? null
            : UUID.fromString(accessToken.getSubject());
    CampaignView created = campaigns.create(request.toDetails(), createdBy);
    return ResponseEntity.created(URI.create("%s/%s".formatted(PATH, created.id())))
        .eTag(IfMatch.etag(created.version()).formattedTag())
        .body(CampaignResponse.from(created));
  }

  /**
   * Reads a campaign with its {@code ETag}, archived or not.
   *
   * @param campaignId the campaign
   * @return the campaign
   */
  @GetMapping("/{campaignId}")
  @PreAuthorize(LoyaltySettingsController.READERS)
  @Operation(operationId = "getLoyaltyCampaign", summary = "Read a loyalty campaign")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = CampaignResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such campaign",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<CampaignResponse> get(@PathVariable UUID campaignId) {
    return respond(campaigns.get(campaignId));
  }

  /**
   * Replaces a campaign's details.
   *
   * @param campaignId the campaign
   * @param ifMatch the {@code ETag} from the last read
   * @param request the new details
   * @return the changed campaign with its new {@code ETag}
   */
  @PutMapping("/{campaignId}")
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(operationId = "updateLoyaltyCampaign", summary = "Change a loyalty campaign")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = CampaignResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The campaign is archived",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The campaign changed since the If-Match version was read",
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
  public ResponseEntity<CampaignResponse> update(
      @PathVariable UUID campaignId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody CampaignRequest request) {
    return respond(campaigns.update(campaignId, IfMatch.require(ifMatch), request.toDetails()));
  }

  /**
   * Archives a campaign. The bonuses it paid keep pointing at it.
   *
   * @param campaignId the campaign
   * @param ifMatch the {@code ETag} from the last read
   * @return an empty 204
   */
  @DeleteMapping("/{campaignId}")
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(operationId = "archiveLoyaltyCampaign", summary = "Archive a loyalty campaign")
  @ApiResponse(responseCode = "204", description = "No Content")
  @ApiResponse(
      responseCode = "412",
      description = "The campaign changed since the If-Match version was read",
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
      @PathVariable UUID campaignId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    campaigns.archive(campaignId, IfMatch.require(ifMatch));
    return ResponseEntity.noContent().build();
  }

  /**
   * Brings an archived campaign back, paused.
   *
   * @param campaignId the campaign
   * @param ifMatch the {@code ETag} from the last read
   * @return the restored campaign with its new {@code ETag}
   */
  @PostMapping("/{campaignId}/restore")
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(
      operationId = "restoreLoyaltyCampaign",
      summary = "Bring an archived loyalty campaign back, paused")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = CampaignResponse.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The campaign changed since the If-Match version was read",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<CampaignResponse> restore(
      @PathVariable UUID campaignId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    return respond(campaigns.restore(campaignId, IfMatch.require(ifMatch)));
  }

  private static ResponseEntity<CampaignResponse> respond(CampaignView campaign) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(campaign.version()).formattedTag())
        .body(CampaignResponse.from(campaign));
  }

  /**
   * A campaign's details. Only the values its type uses are kept: a multiplier campaign has no
   * bonus or items, only an item-bonus campaign has items, and a birthday campaign has no days or
   * locations.
   *
   * @param name what members see
   * @param description more for members
   * @param type what it gives
   * @param multiplier for a multiplier campaign, above 1 and at most 10, two places
   * @param bonusPoints for the bonus types, the points
   * @param menuItemIds for an item-bonus campaign, the items it pays for each unit of
   * @param locationIds the locations it runs at; empty for every location
   * @param daysOfWeek the days it runs, in the order's location's time zone; empty for every day
   * @param startsAt when it starts
   * @param endsAt when it ends, after the start
   * @param minTierId the tier a member needs
   * @param active whether it is switched on
   */
  public record CampaignRequest(
      @NotBlank @Size(max = 100) String name,
      @Size(max = 1000) String description,
      @NotNull Campaign.Type type,
      @Min(1) @Max(10) @Digits(integer = 2, fraction = 2) BigDecimal multiplier,
      @Min(1) @Max(1_000_000) Integer bonusPoints,
      @NotNull @Size(max = 100) Set<@NotNull UUID> menuItemIds,
      @NotNull @Size(max = 100) Set<@NotNull UUID> locationIds,
      @NotNull Set<@NotNull DayOfWeek> daysOfWeek,
      Instant startsAt,
      Instant endsAt,
      UUID minTierId,
      @NotNull Boolean active) {

    /** A campaign ends after it starts. */
    @JsonIgnore
    @jakarta.validation.constraints.AssertTrue(
        message = "must end after it starts: endsAt must be later than startsAt")
    public boolean isEndAfterStart() {
      return startsAt == null || endsAt == null || endsAt.isAfter(startsAt);
    }

    /**
     * A multiplier campaign multiplies by more than 1; the others give bonus points, and an
     * item-bonus campaign names its items.
     */
    @JsonIgnore
    @jakarta.validation.constraints.AssertTrue(
        message = "needs a multiplier above 1, or bonusPoints, and items for an item bonus")
    public boolean hasTheValueOfItsType() {
      if (type == null) {
        return true;
      }
      if (type == Campaign.Type.MULTIPLIER) {
        return multiplier != null && multiplier.compareTo(BigDecimal.ONE) > 0;
      }
      return bonusPoints != null
          && (type != Campaign.Type.ITEM_BONUS || menuItemIds == null || !menuItemIds.isEmpty());
    }

    LoyaltyCampaign.Details toDetails() {
      return new LoyaltyCampaign.Details(
          name,
          description,
          type,
          multiplier,
          bonusPoints,
          menuItemIds,
          locationIds,
          daysOfWeek,
          startsAt,
          endsAt,
          minTierId,
          active);
    }
  }

  /**
   * A campaign.
   *
   * @param id the campaign's id
   * @param name what members see
   * @param description more for members
   * @param type what it gives
   * @param multiplier for a multiplier campaign, what it multiplies by
   * @param bonusPoints for the bonus types, the points
   * @param menuItemIds for an item-bonus campaign, the items
   * @param locationIds the locations it runs at; empty for every location
   * @param daysOfWeek the days it runs; empty for every day
   * @param startsAt when it starts
   * @param endsAt when it ends
   * @param minTierId the tier a member needs
   * @param active whether it is switched on
   * @param status where it stands now
   * @param pointsAwarded the points it paid, less any taken back
   * @param membersReached the members it paid
   * @param archivedAt when it was archived; left out when it is not
   * @param version the version a change must name in {@code If-Match}
   */
  public record CampaignResponse(
      UUID id,
      String name,
      String description,
      Campaign.Type type,
      BigDecimal multiplier,
      Integer bonusPoints,
      List<UUID> menuItemIds,
      List<UUID> locationIds,
      List<DayOfWeek> daysOfWeek,
      Instant startsAt,
      Instant endsAt,
      UUID minTierId,
      boolean active,
      Campaign.Status status,
      long pointsAwarded,
      long membersReached,
      Instant archivedAt,
      long version) {

    static CampaignResponse from(CampaignView campaign) {
      LoyaltyCampaign.Details details = campaign.details();
      // skipcq: JAVA-W1035 a record with many fields, not a class of static members
      return new CampaignResponse(
          campaign.id(),
          details.name(),
          details.description(),
          details.type(),
          details.multiplier(),
          details.bonusPoints(),
          details.menuItemIds().stream().sorted().toList(),
          details.locationIds().stream().sorted().toList(),
          details.daysOfWeek().stream().sorted().toList(),
          details.startsAt(),
          details.endsAt(),
          details.minTierId(),
          details.active(),
          campaign.status(),
          campaign.pointsAwarded(),
          campaign.membersReached(),
          campaign.archivedAt(),
          campaign.version());
    }
  }
}
