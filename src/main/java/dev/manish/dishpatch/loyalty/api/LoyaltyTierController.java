package dev.manish.dishpatch.loyalty.api;

import dev.manish.dishpatch.loyalty.application.LoyaltyTiers;
import dev.manish.dishpatch.loyalty.application.LoyaltyTiers.TierDraft;
import dev.manish.dishpatch.loyalty.application.LoyaltyTiers.TierView;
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
import java.time.Instant;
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
 * The loyalty program's tiers (KAN-130). Owners and managers read them; only owners change them.
 * Tiers are put in a new order by changing their thresholds, and every change refreshes members'
 * tiers in the background. Changes need the {@code ETag} from the last read in {@code If-Match}.
 */
@RestController
@RequestMapping(LoyaltyTierController.PATH)
public class LoyaltyTierController {

  /** Where tiers live. */
  static final String PATH = LoyaltySettingsController.PATH + "/tiers";

  private static final SortAllowlist SORTABLE = SortAllowlist.of("minPoints");

  private static final String ETAG_DESCRIPTION = "Send it back in If-Match";

  private final LoyaltyTiers tiers;

  /**
   * Creates the controller.
   *
   * @param tiers reads and changes tiers
   */
  public LoyaltyTierController(LoyaltyTiers tiers) {
    this.tiers = tiers;
  }

  /**
   * Lists the tiers, lowest threshold first, with the members each one's points reach.
   *
   * @param includeArchived whether to include archived tiers
   * @param pageable the page; only {@code minPoints} may be sorted on
   * @return a page of tiers
   */
  @GetMapping
  @PreAuthorize(LoyaltySettingsController.READERS)
  @Operation(operationId = "listLoyaltyTiers", summary = "List the loyalty program's tiers")
  @ApiResponse(responseCode = "200", description = "OK")
  public PagedModel<TierResponse> list(
      @Parameter(description = "Include archived tiers") @RequestParam(defaultValue = "false")
          boolean includeArchived,
      @ParameterObject @PageableDefault(sort = "minPoints") Pageable pageable) {
    return new PagedModel<>(
        tiers.list(includeArchived, SORTABLE.apply(pageable)).map(TierResponse::from));
  }

  /**
   * Adds a tier.
   *
   * @param request the tier
   * @return the new tier, with its {@code Location} and {@code ETag}
   */
  @PostMapping
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(operationId = "createLoyaltyTier", summary = "Add a loyalty tier")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = {
        @Header(name = HttpHeaders.LOCATION, description = "The new tier"),
        @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION)
      },
      content = @Content(schema = @Schema(implementation = TierResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "Another tier has the same name or threshold",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The program has the most tiers it may",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<TierResponse> create(@Valid @RequestBody TierRequest request) {
    TierView created = tiers.create(request.toDraft());
    return ResponseEntity.created(URI.create("%s/%s".formatted(PATH, created.id())))
        .eTag(IfMatch.etag(created.version()).formattedTag())
        .body(TierResponse.from(created));
  }

  /**
   * Reads a tier with its {@code ETag}, archived or not.
   *
   * @param tierId the tier
   * @return the tier
   */
  @GetMapping("/{tierId}")
  @PreAuthorize(LoyaltySettingsController.READERS)
  @Operation(operationId = "getLoyaltyTier", summary = "Read a loyalty tier")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = TierResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such tier",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<TierResponse> get(@PathVariable UUID tierId) {
    return respond(tiers.get(tierId));
  }

  /**
   * Replaces a tier's details; a new threshold puts it in a new place among the tiers.
   *
   * @param tierId the tier
   * @param ifMatch the {@code ETag} from the last read
   * @param request the new details
   * @return the changed tier with its new {@code ETag}
   */
  @PutMapping("/{tierId}")
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(operationId = "updateLoyaltyTier", summary = "Change a loyalty tier")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = TierResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "Another tier has the same name or threshold, or this one is archived",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The tier changed since the If-Match version was read",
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
  public ResponseEntity<TierResponse> update(
      @PathVariable UUID tierId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody TierRequest request) {
    return respond(tiers.update(tierId, IfMatch.require(ifMatch), request.toDraft()));
  }

  /**
   * Archives a tier. Members it reached fall to the tier their points reach without it.
   *
   * @param tierId the tier
   * @param ifMatch the {@code ETag} from the last read
   * @return an empty 204
   */
  @DeleteMapping("/{tierId}")
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(operationId = "archiveLoyaltyTier", summary = "Archive a loyalty tier")
  @ApiResponse(responseCode = "204", description = "No Content")
  @ApiResponse(
      responseCode = "412",
      description = "The tier changed since the If-Match version was read",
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
      @PathVariable UUID tierId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    tiers.archive(tierId, IfMatch.require(ifMatch));
    return ResponseEntity.noContent().build();
  }

  private static ResponseEntity<TierResponse> respond(TierView tier) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(tier.version()).formattedTag())
        .body(TierResponse.from(tier));
  }

  /**
   * A tier's details.
   *
   * @param name what members see, 1 to 50 characters
   * @param minPoints the qualifying points that reach it
   * @param earnMultiplier what it multiplies an order's points by, 1 to 10, two places
   * @param benefits what members are told they get
   * @param active whether members can reach it
   */
  public record TierRequest(
      @NotBlank @Size(max = 50) String name,
      @NotNull @Min(0) @Max(10_000_000) Integer minPoints,
      @NotNull @Min(1) @Max(10) @Digits(integer = 2, fraction = 2) BigDecimal earnMultiplier,
      @Size(max = 1000) String benefits,
      @NotNull Boolean active) {

    TierDraft toDraft() {
      return new TierDraft(name, minPoints, earnMultiplier, benefits, active);
    }
  }

  /**
   * A tier.
   *
   * @param id the tier's id
   * @param name what members see
   * @param minPoints the qualifying points that reach it
   * @param earnMultiplier what it multiplies an order's points by
   * @param benefits what members are told they get
   * @param active whether members can reach it
   * @param archivedAt when it was archived; left out when it is not
   * @param memberCount the members whose points reach it, as of the last refresh
   * @param version the version a change must name in {@code If-Match}
   */
  public record TierResponse(
      UUID id,
      String name,
      int minPoints,
      BigDecimal earnMultiplier,
      String benefits,
      boolean active,
      Instant archivedAt,
      long memberCount,
      long version) {

    static TierResponse from(TierView tier) {
      return new TierResponse(
          tier.id(),
          tier.name(),
          tier.minPoints(),
          tier.earnMultiplier(),
          tier.benefits(),
          tier.active(),
          tier.archivedAt(),
          tier.memberCount(),
          tier.version());
    }
  }
}
