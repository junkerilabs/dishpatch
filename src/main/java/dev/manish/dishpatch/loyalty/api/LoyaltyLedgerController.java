package dev.manish.dishpatch.loyalty.api;

import dev.manish.dishpatch.loyalty.api.LoyaltyMemberAdminController.LedgerPageResponse;
import dev.manish.dishpatch.loyalty.application.LedgerPosition;
import dev.manish.dishpatch.loyalty.application.LoyaltyLedgerReports;
import dev.manish.dishpatch.loyalty.application.LoyaltyLedgerReports.LedgerFilter;
import dev.manish.dishpatch.loyalty.application.LoyaltyLedgerReports.RedemptionFilter;
import dev.manish.dishpatch.loyalty.application.LoyaltyLedgerReports.RedemptionPage;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.Redemption;
import dev.manish.dishpatch.shared.web.CsvExport;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * The points ledger and the redemptions in it, for staff (KAN-128): every member's rows, newest
 * first and paged by cursor, and the same lists as CSV files of at most {@value
 * LoyaltyLedgerReports#EXPORT_ROWS} rows. Owners and managers read them, with member emails masked
 * for managers; only owners export them with full addresses (KAN-262), and each export is audited.
 *
 * <p>A redemption is a {@code REDEEM} ledger row, on a reward or as pay with points, with whether
 * it was given back. Loyalty may not read orders (ADR 0002), so order numbers, totals and discounts
 * are not shown; each row names its order by id.
 */
@RestController
@RequestMapping(LoyaltySettingsController.PATH)
public class LoyaltyLedgerController {

  private static final List<String> TRANSACTION_COLUMNS =
      List.of(
          "Date",
          "Member",
          "Email",
          "Type",
          "Points",
          "Balance after",
          "Order",
          "Campaign",
          "Reward",
          "Reason",
          "Internal note",
          "By");

  private static final List<String> REDEMPTION_COLUMNS =
      List.of("Date", "Member", "Email", "Redeemed", "Points spent", "Order", "Reversed at");

  private static final String PAY_WITH_POINTS = "Pay with points";

  private final LoyaltyLedgerReports ledger;
  private final Clock clock;

  /**
   * Creates the controller.
   *
   * @param ledger reads the ledger and records exports
   * @param clock the date in an export's file name
   */
  public LoyaltyLedgerController(LoyaltyLedgerReports ledger, Clock clock) {
    this.ledger = ledger;
    this.clock = clock;
  }

  /**
   * Pages every member's points history, newest first, with staff notes and who made each change.
   *
   * @param query the filters
   * @param userId only this member's rows
   * @param search part of the member's name, or their whole email
   * @param cursor the previous page's {@code nextCursor}
   * @param size the most rows on the page
   * @param authentication the caller; only an owner sees full email addresses
   * @return one page
   */
  @GetMapping("/transactions")
  @PreAuthorize(LoyaltySettingsController.READERS)
  @Operation(
      operationId = "listLoyaltyTransactions",
      summary = "Page every member's points history, newest first")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "400",
      description = "A filter, cursor or size is not valid",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public LedgerPageResponse transactions(
      @Valid @ParameterObject LedgerQuery query,
      @Parameter(description = "Only this member's rows") @RequestParam(required = false)
          UUID userId,
      @Parameter(description = "Part of the member's name, or their whole email")
          @RequestParam(required = false)
          @Size(max = 100) String search,
      @Parameter(description = "The previous page's nextCursor")
          @RequestParam(required = false)
          @Size(max = 200) String cursor,
      @Parameter(description = "The most rows on the page")
          @RequestParam(defaultValue = "" + LoyaltyMemberAdminController.DEFAULT_SIZE)
          @Min(1) @Max(LoyaltyMemberAdminController.MAX_SIZE) int size,
      Authentication authentication) {
    return LedgerPageResponse.from(
        ledger.transactions(
            query.filter(userId, search),
            cursor == null ? null : PageCursor.position(cursor),
            size),
        MemberEmails.showsInLists(authentication));
  }

  /**
   * Exports every member's points history as CSV, newest first.
   *
   * @param query the filters
   * @param userId only this member's rows
   * @param search part of the member's name, or their whole email
   * @return the file
   */
  @GetMapping("/transactions/export")
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(
      operationId = "exportLoyaltyTransactions",
      summary = "Export every member's points history as CSV, newest first")
  @ApiResponse(
      responseCode = "200",
      description = "At most 50,000 rows, newest first",
      content = @Content(mediaType = CsvExport.TEXT_CSV, schema = @Schema(type = "string")))
  @ApiResponse(
      responseCode = "400",
      description = "A filter is not valid",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<StreamingResponseBody> exportTransactions(
      @Valid @ParameterObject LedgerQuery query,
      @Parameter(description = "Only this member's rows") @RequestParam(required = false)
          UUID userId,
      @Parameter(description = "Part of the member's name, or their whole email")
          @RequestParam(required = false)
          @Size(max = 100) String search) {
    LedgerFilter filter = query.filter(userId, search);
    ledger.beginTransactionExport(filter);
    return CsvExport.response(
        exportName("transactions"),
        LoyaltyLedgerReports.EXPORT_ROWS,
        TRANSACTION_COLUMNS,
        table ->
            ledger.eachTransaction(
                filter,
                row ->
                    table.add(
                        row.createdAt(),
                        row.member().name(),
                        row.member().email(),
                        row.type(),
                        row.points(),
                        row.balanceAfter(),
                        row.orderId(),
                        row.campaignName(),
                        row.rewardName(),
                        row.reason(),
                        row.internalNote(),
                        row.createdByName())));
  }

  /**
   * Pages the points members spent, newest first, with whether each was given back.
   *
   * @param query the filters
   * @param cursor the previous page's {@code nextCursor}
   * @param size the most rows on the page
   * @param authentication the caller; only an owner sees full email addresses
   * @return one page
   */
  @GetMapping("/redemptions")
  @PreAuthorize(LoyaltySettingsController.READERS)
  @Operation(
      operationId = "listLoyaltyRedemptions",
      summary = "Page the points members spent, newest first")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "400",
      description = "A filter, cursor or size is not valid",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public RedemptionPageResponse redemptions(
      @Valid @ParameterObject RedemptionQuery query,
      @Parameter(description = "The previous page's nextCursor")
          @RequestParam(required = false)
          @Size(max = 200) String cursor,
      @Parameter(description = "The most rows on the page")
          @RequestParam(defaultValue = "" + LoyaltyMemberAdminController.DEFAULT_SIZE)
          @Min(1) @Max(LoyaltyMemberAdminController.MAX_SIZE) int size,
      Authentication authentication) {
    RedemptionPage page =
        ledger.redemptions(
            query.filter(), cursor == null ? null : PageCursor.position(cursor), size);
    LedgerPosition next = page.next();
    boolean owner = MemberEmails.showsInLists(authentication);
    return new RedemptionPageResponse(
        page.redemptions().stream().map(row -> MemberEmails.shown(row, owner)).toList(),
        next == null ? null : PageCursor.write(next));
  }

  /**
   * Exports the points members spent as CSV, newest first.
   *
   * @param query the filters
   * @return the file
   */
  @GetMapping("/redemptions/export")
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(
      operationId = "exportLoyaltyRedemptions",
      summary = "Export the points members spent as CSV, newest first")
  @ApiResponse(
      responseCode = "200",
      description = "At most 50,000 rows, newest first",
      content = @Content(mediaType = CsvExport.TEXT_CSV, schema = @Schema(type = "string")))
  @ApiResponse(
      responseCode = "400",
      description = "A filter is not valid",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<StreamingResponseBody> exportRedemptions(
      @Valid @ParameterObject RedemptionQuery query) {
    RedemptionFilter filter = query.filter();
    ledger.beginRedemptionExport(filter);
    return CsvExport.response(
        exportName("redemptions"),
        LoyaltyLedgerReports.EXPORT_ROWS,
        REDEMPTION_COLUMNS,
        table ->
            ledger.eachRedemption(
                filter,
                row ->
                    table.add(
                        row.createdAt(),
                        row.member().name(),
                        row.member().email(),
                        row.kind() == Redemption.Kind.POINTS ? PAY_WITH_POINTS : row.rewardName(),
                        row.pointsSpent(),
                        row.orderId(),
                        row.reversedAt())));
  }

  /** The file name of an export, such as {@code loyalty-transactions-2026-12-22.csv}. */
  private String exportName(String name) {
    return "loyalty-%s-%s.csv".formatted(name, LocalDate.now(clock.withZone(ZoneOffset.UTC)));
  }

  /**
   * The ledger filters a list and its export share.
   *
   * @param from the first local day
   * @param to the last local day, inclusive
   * @param timeZone the IANA time zone the days are counted in; UTC when absent
   * @param type the kinds of change to include; none for every kind
   * @param campaignId only rows this campaign paid
   * @param rewardId only rows that bought this reward
   */
  public record LedgerQuery(
      @Parameter(description = "The first local day") LocalDate from,
      @Parameter(description = "The last local day, inclusive") LocalDate to,
      @Parameter(description = "The IANA time zone the days are counted in; UTC when absent")
          @Schema(defaultValue = "UTC")
          @Size(max = 64) String timeZone,
      @Parameter(description = "Kinds of change to include; none for every kind")
          Set<LedgerEntry.Type> type,
      @Parameter(description = "Only rows this campaign paid") UUID campaignId,
      @Parameter(description = "Only rows that bought this reward") UUID rewardId) {

    /** The filter, for one member or every member. */
    LedgerFilter filter(UUID userId, String search) {
      return new LedgerFilter(userId, type, from, to, zone(timeZone), campaignId, rewardId, search);
    }
  }

  /**
   * The redemption filters a list and its export share.
   *
   * @param from the first local day
   * @param to the last local day, inclusive
   * @param timeZone the IANA time zone the days are counted in; UTC when absent
   * @param kind rewards or pay with points; absent for both
   * @param rewardId only redemptions of this reward
   * @param userId only this member's redemptions
   * @param search part of the member's name, or their whole email
   * @param includeReversed whether to include redemptions given back; false when absent
   */
  public record RedemptionQuery(
      @Parameter(description = "The first local day") LocalDate from,
      @Parameter(description = "The last local day, inclusive") LocalDate to,
      @Parameter(description = "The IANA time zone the days are counted in; UTC when absent")
          @Schema(defaultValue = "UTC")
          @Size(max = 64) String timeZone,
      @Parameter(description = "Rewards or pay with points; absent for both") Redemption.Kind kind,
      @Parameter(description = "Only redemptions of this reward") UUID rewardId,
      @Parameter(description = "Only this member's redemptions") UUID userId,
      @Parameter(description = MemberEmails.SEARCH) @Size(max = 100) String search,
      @Parameter(description = "Include redemptions given back; false when absent")
          @Schema(defaultValue = "false")
          Boolean includeReversed) {

    RedemptionFilter filter() {
      return new RedemptionFilter(
          userId,
          from,
          to,
          zone(timeZone),
          kind,
          rewardId,
          search,
          Boolean.TRUE.equals(includeReversed));
    }
  }

  /** A time zone the caller named, or UTC. */
  static String zone(String timeZone) {
    return timeZone == null || timeZone.isBlank() ? "UTC" : timeZone;
  }

  /**
   * One page of redemptions.
   *
   * @param redemptions the redemptions, newest first
   * @param nextCursor pass as {@code cursor} for the next page; absent on the last page
   */
  public record RedemptionPageResponse(List<Redemption> redemptions, String nextCursor) {}
}
