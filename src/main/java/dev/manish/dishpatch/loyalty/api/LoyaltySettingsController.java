package dev.manish.dishpatch.loyalty.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.loyalty.application.LoyaltyProgramSettings;
import dev.manish.dishpatch.loyalty.application.LoyaltyProgramSettings.ProgramSettings;
import dev.manish.dishpatch.loyalty.application.LoyaltyStats;
import dev.manish.dishpatch.loyalty.application.LoyaltyStats.DayPoints;
import dev.manish.dishpatch.loyalty.application.LoyaltyStats.ProgramStats;
import dev.manish.dishpatch.loyalty.application.LoyaltyStats.RewardCount;
import dev.manish.dishpatch.loyalty.application.LoyaltyStats.TierCount;
import dev.manish.dishpatch.loyalty.domain.ProgramTerms;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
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
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The loyalty program's settings and numbers (KAN-126). Owners and managers read them; only owners
 * change the settings, because the program covers every location. A change needs the {@code ETag}
 * from the last read in {@code If-Match}; the defaults read as version 0.
 */
@RestController
@RequestMapping(LoyaltySettingsController.PATH)
public class LoyaltySettingsController {

  /** Where the program's endpoints live. */
  static final String PATH = "/api/v1/loyalty";

  /** Reads: owners and, through the role ladder, managers. */
  static final String READERS = "hasRole('MANAGER')";

  /** Changes: owners only. */
  static final String WRITERS = "hasRole('OWNER')";

  private static final String ETAG_DESCRIPTION = "Send it back in If-Match";

  private final LoyaltyProgramSettings settings;
  private final LoyaltyStats stats;

  /**
   * Creates the controller.
   *
   * @param settings reads and changes the settings
   * @param stats works out the numbers
   */
  public LoyaltySettingsController(LoyaltyProgramSettings settings, LoyaltyStats stats) {
    this.settings = settings;
    this.stats = stats;
  }

  /**
   * Reads the settings with their {@code ETag}.
   *
   * @return the settings
   */
  @GetMapping("/settings")
  @PreAuthorize(READERS)
  @Operation(operationId = "getLoyaltySettings", summary = "Read the loyalty program's settings")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = SettingsResponse.class)))
  public ResponseEntity<SettingsResponse> get() {
    return respond(settings.get());
  }

  /**
   * Replaces every setting.
   *
   * @param ifMatch the {@code ETag} from the last read
   * @param request the new settings
   * @return the saved settings with their new {@code ETag}
   */
  @PutMapping("/settings")
  @PreAuthorize(WRITERS)
  @Operation(
      operationId = "replaceLoyaltySettings",
      summary = "Replace the loyalty program's settings")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = SettingsResponse.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The settings changed since the If-Match version was read",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "A location does not exist",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<SettingsResponse> replace(
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody SettingsRequest request) {
    return respond(
        settings.replace(
            IfMatch.require(ifMatch),
            request.enabled(),
            request.signupBonus(),
            request.terms(),
            request.locationIds()));
  }

  /**
   * Works out the program's numbers for a period of local days.
   *
   * @param from the first day
   * @param to the last day, inclusive
   * @param timeZone the IANA time zone the days are counted in
   * @return the numbers
   */
  @GetMapping("/stats")
  @PreAuthorize(READERS)
  @Operation(operationId = "getLoyaltyStats", summary = "Read the loyalty program's numbers")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "400",
      description = "The period or time zone is not valid",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public StatsResponse stats(
      @Parameter(description = "The first local day") @RequestParam LocalDate from,
      @Parameter(description = "The last local day, inclusive") @RequestParam LocalDate to,
      @Parameter(description = "The IANA time zone days are counted in")
          @RequestParam(defaultValue = "UTC")
          @Size(max = 64) String timeZone) {
    return StatsResponse.from(from, to, timeZone, stats.report(from, to, timeZone));
  }

  private static ResponseEntity<SettingsResponse> respond(ProgramSettings saved) {
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(saved.version()).formattedTag())
        .body(SettingsResponse.from(saved));
  }

  /**
   * Every setting of the program, replaced as a whole.
   *
   * @param enabled whether the program is on
   * @param pointsPerDollar points per whole currency unit paid, 0 to 1000, two places
   * @param pointsDiscountEnabled whether members may pay with points
   * @param redeemPoints the points in one pay-with-points block
   * @param redeemValue what one block takes off, 0.01 to 10000
   * @param minRedeemPoints the fewest points one redemption may use, at least one block
   * @param maxRedeemPercent the largest share of the subtotal after the coupon points may pay
   * @param signupBonus the points paid once with a member's first earning order
   * @param tiersEnabled whether tiers apply
   * @param tierWindowMonths the months of earning that count toward a tier; 0 for all time
   * @param expiryEnabled whether points expire
   * @param expiryMonths the months without activity after which the balance expires
   * @param locationIds the locations the program runs at; empty for every location
   */
  public record SettingsRequest(
      @NotNull Boolean enabled,
      @NotNull @Min(0) @Max(1000) @Digits(integer = 4, fraction = 2) BigDecimal pointsPerDollar,
      @NotNull Boolean pointsDiscountEnabled,
      @NotNull @Min(1) @Max(1_000_000) Integer redeemPoints,
      @NotNull @Positive @Max(10000) @Digits(integer = 5, fraction = 2) BigDecimal redeemValue,
      @NotNull @Min(1) @Max(1_000_000) Integer minRedeemPoints,
      @NotNull @Min(1) @Max(100) Integer maxRedeemPercent,
      @NotNull @Min(0) @Max(1_000_000) Integer signupBonus,
      @NotNull Boolean tiersEnabled,
      @NotNull @Min(0) @Max(120) Integer tierWindowMonths,
      @NotNull Boolean expiryEnabled,
      @NotNull @Min(1) @Max(120) Integer expiryMonths,
      @NotNull @Size(max = 100) Set<@NotNull UUID> locationIds) {

    /** A redemption that meets the minimum must be possible, so the minimum is a block or more. */
    @JsonIgnore
    @jakarta.validation.constraints.AssertTrue(
        message = "must be at least the points in one redemption block")
    public boolean isMinRedeemPointsAtLeastOneBlock() {
      return minRedeemPoints == null || redeemPoints == null || minRedeemPoints >= redeemPoints;
    }

    ProgramTerms terms() {
      return new ProgramTerms(
          pointsPerDollar,
          pointsDiscountEnabled,
          redeemPoints,
          redeemValue,
          minRedeemPoints,
          maxRedeemPercent,
          tiersEnabled,
          tierWindowMonths,
          expiryEnabled,
          expiryMonths);
    }
  }

  /**
   * The program's settings.
   *
   * @param enabled whether the program is on
   * @param pointsPerDollar points per whole currency unit paid
   * @param pointsDiscountEnabled whether members may pay with points
   * @param redeemPoints the points in one pay-with-points block
   * @param redeemValue what one block takes off
   * @param minRedeemPoints the fewest points one redemption may use
   * @param maxRedeemPercent the largest share of the subtotal after the coupon points may pay
   * @param signupBonus the points paid once with a member's first earning order
   * @param tiersEnabled whether tiers apply
   * @param tierWindowMonths the months of earning that count toward a tier; 0 for all time
   * @param expiryEnabled whether points expire
   * @param expiryMonths the months without activity after which the balance expires
   * @param locationIds the locations the program runs at; empty for every location
   * @param version the version a change must name in {@code If-Match}
   */
  public record SettingsResponse(
      boolean enabled,
      BigDecimal pointsPerDollar,
      boolean pointsDiscountEnabled,
      int redeemPoints,
      BigDecimal redeemValue,
      int minRedeemPoints,
      int maxRedeemPercent,
      int signupBonus,
      boolean tiersEnabled,
      int tierWindowMonths,
      boolean expiryEnabled,
      int expiryMonths,
      List<UUID> locationIds,
      long version) {

    static SettingsResponse from(ProgramSettings saved) {
      ProgramTerms terms = saved.terms();
      // skipcq: JAVA-W1035 a record with many fields, not a class of static members
      return new SettingsResponse(
          saved.enabled(),
          terms.pointsPerDollar(),
          terms.pointsDiscountEnabled(),
          terms.redeemPoints(),
          terms.redeemValue(),
          terms.minRedeemPoints(),
          terms.maxRedeemPercent(),
          saved.signupBonus(),
          terms.tiersEnabled(),
          terms.tierWindowMonths(),
          terms.expiryEnabled(),
          terms.expiryMonths(),
          saved.locationIds().stream().sorted().toList(),
          saved.version());
    }
  }

  /**
   * The program's numbers for a period.
   *
   * @param from the first local day
   * @param to the last local day, inclusive
   * @param timeZone the time zone the days are counted in
   * @param issued points earned or given
   * @param redeemed points spent, less those given back
   * @param reversed earned points taken back
   * @param expired points that expired
   * @param adjustedOut points staff removed
   * @param redemptionRate redeemed over issued, three places; left out when none were issued
   * @param activeMembers members who earned, were given or spent points in the period
   * @param membersWithPoints members holding points now
   * @param outstandingPoints the points members hold now
   * @param outstandingValue what they are worth at the block value, in the currency of the location
   *     they are spent at; left out when paying with points is off
   * @param days the points moved on each day that had any
   * @param tiers members who ever earned, by the tier their points reach; no tier id for none
   * @param topRewards the most redeemed rewards in the period
   */
  public record StatsResponse(
      LocalDate from,
      LocalDate to,
      String timeZone,
      long issued,
      long redeemed,
      long reversed,
      long expired,
      long adjustedOut,
      BigDecimal redemptionRate,
      long activeMembers,
      long membersWithPoints,
      long outstandingPoints,
      @Schema(
              description =
                  "What all those points are worth at the block value, parts of a block included,"
                      + " two places: what the program could still cost, not what members can use"
                      + " today. Absent when paying with points is off")
          BigDecimal outstandingValue,
      List<DayPoints> days,
      List<TierCount> tiers,
      List<RewardCount> topRewards) {

    static StatsResponse from(LocalDate from, LocalDate to, String timeZone, ProgramStats stats) {
      // skipcq: JAVA-W1035 a record with many fields, not a class of static members
      return new StatsResponse(
          from,
          to,
          timeZone,
          stats.issued(),
          stats.redeemed(),
          stats.reversed(),
          stats.expired(),
          stats.adjustedOut(),
          stats.redemptionRate(),
          stats.activeMembers(),
          stats.membersWithPoints(),
          stats.outstandingPoints(),
          stats.outstandingValue(),
          stats.days(),
          stats.tiers(),
          stats.topRewards());
    }
  }
}
