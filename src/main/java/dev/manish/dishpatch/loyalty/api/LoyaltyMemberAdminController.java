package dev.manish.dishpatch.loyalty.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.loyalty.application.LedgerPosition;
import dev.manish.dishpatch.loyalty.application.LoyaltyAdjustments;
import dev.manish.dishpatch.loyalty.application.LoyaltyAdjustments.Adjusted;
import dev.manish.dishpatch.loyalty.application.LoyaltyAdjustments.Adjustment;
import dev.manish.dishpatch.loyalty.application.LoyaltyAdjustments.Outcome;
import dev.manish.dishpatch.loyalty.application.LoyaltyAdjustments.Pending;
import dev.manish.dishpatch.loyalty.application.LoyaltyLedgerReports;
import dev.manish.dishpatch.loyalty.application.LoyaltyLedgerReports.LedgerPage;
import dev.manish.dishpatch.loyalty.application.LoyaltyMemberAdmin;
import dev.manish.dishpatch.loyalty.application.LoyaltyMemberAdmin.MemberDetail;
import dev.manish.dishpatch.loyalty.application.LoyaltyMemberAdmin.MemberFilter;
import dev.manish.dishpatch.loyalty.application.LoyaltyMemberAdmin.MemberPage;
import dev.manish.dishpatch.loyalty.application.LoyaltyMemberAdmin.MemberPosition;
import dev.manish.dishpatch.loyalty.application.LoyaltyMemberAdmin.MemberSummary;
import dev.manish.dishpatch.loyalty.domain.AdjustmentLimit;
import dev.manish.dishpatch.loyalty.domain.LedgerLine;
import dev.manish.dishpatch.loyalty.domain.MemberListing;
import dev.manish.dishpatch.loyalty.domain.MemberSort;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.web.CsvExport;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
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
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * Loyalty members for staff (KAN-127, KAN-128): the member list and its CSV export, one member's
 * page and points history, manual adjustments, and the tier staff set for a member. Members are
 * named by their user id. Owners and managers read every member and adjust points, managers within
 * a smaller limit; only owners set or clear a tier, export members, or see full email addresses
 * (KAN-262): members belong to the whole restaurant, not one location, so a manager's member list,
 * member page and transaction lists mask emails instead of scoping by location. A tier change needs
 * the {@code ETag} from the member's page in {@code If-Match}.
 */
@RestController
@RequestMapping(LoyaltyMemberAdminController.PATH)
public class LoyaltyMemberAdminController {

  /** Where members live. */
  static final String PATH = LoyaltySettingsController.PATH + "/members";

  static final int DEFAULT_SIZE = 25;
  static final int MAX_SIZE = 100;

  private static final String ETAG_DESCRIPTION = "Send it back in If-Match";
  private static final String NOT_A_MEMBER = "The user is not a loyalty member";
  private static final String SORT_HELP =
      "balance, lifetimePoints, lastActivityAt, name or joinedAt; asc or desc";

  private static final List<String> MEMBER_COLUMNS =
      List.of(
          "Member ID",
          "Name",
          "Email",
          "Tier",
          "Balance",
          "Points owed",
          "Lifetime points",
          "Last activity",
          "Points expire",
          "Joined",
          "Left");

  private final LoyaltyMemberAdmin admin;
  private final LoyaltyAdjustments adjustments;
  private final LoyaltyLedgerReports ledger;
  private final Clock clock;

  /**
   * Creates the controller.
   *
   * @param admin reads and changes members
   * @param adjustments adjusts members' points
   * @param ledger reads a member's history
   * @param clock the date in an export's file name
   */
  public LoyaltyMemberAdminController(
      LoyaltyMemberAdmin admin,
      LoyaltyAdjustments adjustments,
      LoyaltyLedgerReports ledger,
      Clock clock) {
    this.admin = admin;
    this.adjustments = adjustments;
    this.ledger = ledger;
    this.clock = clock;
  }

  /**
   * Pages the members, by balance (largest first) unless asked otherwise.
   *
   * @param query the filters and sort
   * @param cursor the previous page's {@code nextCursor}
   * @param size the most members on the page
   * @param authentication the caller; only an owner sees full email addresses
   * @return one page
   */
  @GetMapping
  @PreAuthorize(LoyaltySettingsController.READERS)
  @Operation(operationId = "listLoyaltyMembers", summary = "Page the loyalty members")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "400",
      description = "A filter, sort, cursor or size is not valid",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public MemberPageResponse list(
      @Valid @ParameterObject MemberQuery query,
      @Parameter(description = "The previous page's nextCursor")
          @RequestParam(required = false)
          @Size(max = 400) String cursor,
      @Parameter(description = "The most members on the page")
          @RequestParam(defaultValue = "" + DEFAULT_SIZE)
          @Min(1) @Max(MAX_SIZE) int size,
      Authentication authentication) {
    boolean owner = MemberEmails.showsInLists(authentication);
    MemberOrder order = MemberOrder.parse(query.sort());
    MemberPage page =
        admin.members(
            query.filter(),
            order.sort(),
            order.descending(),
            cursor == null ? null : order.read(cursor),
            size);
    return new MemberPageResponse(
        page.members().stream().map(summary -> MemberResponse.from(summary, owner)).toList(),
        page.next() == null ? null : order.write(page.next()));
  }

  /**
   * Exports the members as CSV, in the order asked for.
   *
   * @param query the filters and sort
   * @return the file
   */
  @GetMapping("/export")
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(operationId = "exportLoyaltyMembers", summary = "Export the loyalty members as CSV")
  @ApiResponse(
      responseCode = "200",
      description = "At most 50,000 rows, in the order asked for",
      content = @Content(mediaType = CsvExport.TEXT_CSV, schema = @Schema(type = "string")))
  @ApiResponse(
      responseCode = "400",
      description = "A filter or sort is not valid",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<StreamingResponseBody> export(@Valid @ParameterObject MemberQuery query) {
    MemberOrder order = MemberOrder.parse(query.sort());
    MemberFilter filter = query.filter();
    admin.beginExport(filter);
    return CsvExport.response(
        "loyalty-members-%s.csv".formatted(LocalDate.now(clock.withZone(ZoneOffset.UTC))),
        LoyaltyLedgerReports.EXPORT_ROWS,
        MEMBER_COLUMNS,
        table ->
            admin.eachMember(
                filter,
                order.sort(),
                order.descending(),
                summary -> {
                  MemberListing member = summary.member();
                  table.add(
                      member.userId(),
                      member.name(),
                      member.email(),
                      member.tierName(),
                      member.balance(),
                      member.pointsOwed(),
                      member.lifetimePoints(),
                      member.lastActivityAt(),
                      summary.expiresAt(),
                      member.joinedAt(),
                      member.leftAt());
                }));
  }

  /**
   * Reads a member's page with its {@code ETag}.
   *
   * @param userId the user who is the member
   * @param authentication the caller; only an owner sees the full email address
   * @return the member
   */
  @GetMapping("/{userId}")
  @PreAuthorize(LoyaltySettingsController.READERS)
  @Operation(operationId = "getLoyaltyMember", summary = "Read a loyalty member")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = MemberDetail.class)))
  @ApiResponse(
      responseCode = "404",
      description = NOT_A_MEMBER,
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<MemberDetail> get(
      @PathVariable UUID userId, Authentication authentication) {
    return respond(MemberEmails.shown(admin.member(userId), MemberEmails.isOwner(authentication)));
  }

  /**
   * Pages a member's points history, newest first, with staff notes and who made each change.
   *
   * @param userId the user who is the member
   * @param query the filters
   * @param cursor the previous page's {@code nextCursor}
   * @param size the most rows on the page
   * @param authentication the caller; only an owner sees full email addresses
   * @return one page
   */
  @GetMapping("/{userId}/transactions")
  @PreAuthorize(LoyaltySettingsController.READERS)
  @Operation(
      operationId = "listLoyaltyMemberTransactions",
      summary = "Page a loyalty member's points history, newest first")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "400",
      description = "A filter, cursor or size is not valid",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "404",
      description = NOT_A_MEMBER,
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public LedgerPageResponse transactions(
      @PathVariable UUID userId,
      @Valid @ParameterObject LoyaltyLedgerController.LedgerQuery query,
      @Parameter(description = "The previous page's nextCursor")
          @RequestParam(required = false)
          @Size(max = 200) String cursor,
      @Parameter(description = "The most rows on the page")
          @RequestParam(defaultValue = "" + DEFAULT_SIZE)
          @Min(1) @Max(MAX_SIZE) int size,
      Authentication authentication) {
    return LedgerPageResponse.from(
        ledger.memberTransactions(
            userId,
            query.filter(null, null),
            cursor == null ? null : PageCursor.position(cursor),
            size),
        MemberEmails.showsInLists(authentication));
  }

  /**
   * Adds or removes points by hand. Nobody adjusts their own points. Owners may move up to a
   * million points at once. Managers may move up to {@value AdjustmentLimit#MANAGER_POINTS} at once
   * and add up to {@value AdjustmentLimit#MANAGER_DAILY_POINTS} in 24 hours; a larger adjustment is
   * kept for an owner to approve (202). The balance never goes below zero. An operator inside the
   * restaurant may move what an owner may (KAN-355).
   *
   * @param userId the user; they become a member if they are not one yet
   * @param request the points and texts
   * @param authentication the caller, whose role sets the limits
   * @return the ledger row posted (200), or the request kept for an owner (202)
   */
  @PostMapping("/{userId}/adjustments")
  @PreAuthorize(LoyaltySettingsController.READERS)
  @Operation(operationId = "adjustLoyaltyPoints", summary = "Add or remove a member's points")
  @ApiResponse(
      responseCode = "200",
      description = "Posted",
      content = @Content(schema = @Schema(implementation = Adjusted.class)))
  @ApiResponse(
      responseCode = "202",
      description = "Over the manager's limits: kept for an owner to approve",
      content = @Content(schema = @Schema(implementation = Pending.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such user",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          """
          One of three codes. LOYALTY_ADJUSTMENT_SELF: the user is the caller; nobody adjusts \
          their own points. LOYALTY_ADJUSTMENT_OVER_LIMIT: more than a million points either \
          way. LOYALTY_INSUFFICIENT_POINTS: removing more than the balance.\
          """,
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Object> adjust(
      @PathVariable UUID userId,
      @Valid @RequestBody AdjustmentRequest request,
      Authentication authentication) {
    Adjustment adjustment =
        new Adjustment(request.points(), request.reason(), request.internalNote());
    if (TokenAudience.OPERATOR_ACCESS.isFor(authentication)) {
      return ResponseEntity.ok(adjustments.adjustAsOperator(userId, adjustment));
    }
    boolean owner = MemberEmails.isOwner(authentication);
    Outcome outcome =
        adjustments.adjust(
            userId,
            adjustment,
            UUID.fromString(authentication.getName()),
            owner ? AdjustmentLimit.OWNER : AdjustmentLimit.MANAGER);
    return outcome.posted() != null
        ? ResponseEntity.ok(outcome.posted())
        : ResponseEntity.status(HttpStatus.ACCEPTED).body(outcome.waiting());
  }

  /**
   * Puts a member in a tier, whatever their points reach, until a time or until cleared.
   *
   * @param userId the user who is the member
   * @param ifMatch the {@code ETag} from the member's page
   * @param request the tier, the end and why
   * @param authentication the caller
   * @return the member with their new {@code ETag}
   */
  @PutMapping("/{userId}/tier-override")
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(operationId = "setLoyaltyTierOverride", summary = "Put a member in a tier")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = ETAG_DESCRIPTION),
      content = @Content(schema = @Schema(implementation = MemberDetail.class)))
  @ApiResponse(
      responseCode = "404",
      description = NOT_A_MEMBER,
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The member changed since the If-Match version was read",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The tier is not active, or the end is not in the future",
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
  public ResponseEntity<MemberDetail> setTierOverride(
      @PathVariable UUID userId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody TierOverrideRequest request,
      Authentication authentication) {
    return respond(
        admin.overrideTier(
            userId,
            IfMatch.require(ifMatch),
            request.tierId(),
            request.until(),
            request.note(),
            staffId(authentication)));
  }

  /**
   * Clears the tier staff set for a member, so they are back in the tier their points reach.
   *
   * @param userId the user who is the member
   * @param ifMatch the {@code ETag} from the member's page
   * @param note why, up to 255 characters
   * @param authentication the caller
   * @return an empty 204
   */
  @DeleteMapping("/{userId}/tier-override")
  @PreAuthorize(LoyaltySettingsController.WRITERS)
  @Operation(operationId = "clearLoyaltyTierOverride", summary = "Clear a member's tier override")
  @ApiResponse(responseCode = "204", description = "No Content")
  @ApiResponse(
      responseCode = "404",
      description = NOT_A_MEMBER,
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "412",
      description = "The member changed since the If-Match version was read",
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
  public ResponseEntity<Void> clearTierOverride(
      @PathVariable UUID userId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Parameter(description = "Why the override is cleared")
          @RequestParam(required = false)
          @Size(max = 255) String note,
      Authentication authentication) {
    admin.clearTierOverride(userId, IfMatch.require(ifMatch), note, staffId(authentication));
    return ResponseEntity.noContent().build();
  }

  /** The caller, or nobody for an operator, who is none of the restaurant's users. */
  private static @Nullable UUID staffId(Authentication authentication) {
    return TokenAudience.OPERATOR_ACCESS.isFor(authentication)
        ? null
        : UUID.fromString(authentication.getName());
  }

  private static ResponseEntity<MemberDetail> respond(MemberDetail member) {
    return ResponseEntity.ok().eTag(IfMatch.etag(member.version()).formattedTag()).body(member);
  }

  /**
   * The member filters and sort a list and its export share.
   *
   * @param search part of the member's name, or their whole email
   * @param tierId only members whose tier in force, as of the last tier refresh, is this one
   * @param withoutTier only members with no tier in force
   * @param hasBalance only members with points, or only those with none
   * @param sort the property and direction to sort by; balance, largest first, when absent
   */
  public record MemberQuery(
      @Parameter(description = MemberEmails.SEARCH) @Size(max = 100) String search,
      @Parameter(description = "Only members in this tier") UUID tierId,
      @Parameter(description = "Only members with no tier") @Schema(defaultValue = "false")
          Boolean withoutTier,
      @Parameter(description = "Only members with points (true) or none (false)")
          Boolean hasBalance,
      @Parameter(description = SORT_HELP)
          @Schema(defaultValue = "balance,desc")
          @Pattern(regexp = "[A-Za-z]+(,(asc|desc|ASC|DESC))?")
          String sort) {

    MemberFilter filter() {
      return new MemberFilter(search, tierId, Boolean.TRUE.equals(withoutTier), hasBalance);
    }

    /** The sort asked for, or balance, largest first. */
    @Override
    public String sort() {
      return sort == null ? "balance,desc" : sort;
    }
  }

  /**
   * The sort the list was asked for, which a member cursor names so a cursor made for one sort is
   * refused for another.
   *
   * @param sort what to sort by
   * @param descending whether largest, latest or last comes first
   */
  record MemberOrder(MemberSort sort, boolean descending) {

    private static final String DESC = "desc";

    /**
     * Reads the {@code sort} parameter, such as {@code name,asc}; the direction defaults to
     * descending.
     *
     * @param sort the parameter
     * @return the order
     * @throws ResponseStatusException with 400 for a property that cannot be sorted by
     */
    static MemberOrder parse(String sort) {
      String[] parts = sort.split(",", 2);
      MemberSort by =
          MemberSort.byProperty(parts[0])
              .orElseThrow(() ->
                  new ResponseStatusException(
                      HttpStatus.BAD_REQUEST,
                      "Sorting is supported only by: balance, lifetimePoints, lastActivityAt,"
                          .concat(" name, joinedAt")));
      return new MemberOrder(
          by, parts.length == 1 || DESC.equals(parts[1].toLowerCase(Locale.ROOT)));
    }

    /** The cursor for the end of a page. */
    String write(MemberPosition position) {
      return PageCursor.encode(
          token(), position.memberId().toString(), sort.format(position.value()));
    }

    /** The end of the previous page, from a cursor made for this order. */
    MemberPosition read(String cursor) {
      List<String> parts = PageCursor.decode(cursor, 3);
      if (!token().equals(parts.get(0))) {
        throw PageCursor.invalid();
      }
      try {
        return new MemberPosition(sort.parse(parts.get(2)), UUID.fromString(parts.get(1)));
      } catch (IllegalArgumentException notOurs) {
        throw PageCursor.invalid();
      }
    }

    private String token() {
      return "%s,%s".formatted(sort.property(), descending ? DESC : "asc");
    }
  }

  /**
   * One page of members.
   *
   * @param members the members
   * @param nextCursor pass as {@code cursor} for the next page; absent on the last page
   */
  public record MemberPageResponse(List<MemberResponse> members, String nextCursor) {}

  /**
   * A member in the list.
   *
   * @param userId the user who is the member; the id in the member's paths
   * @param name their name
   * @param email their email
   * @param accountActive whether their account can sign in; false once it is disabled
   * @param joinedAt when they became a member
   * @param leftAt when they opted out; absent while in the program
   * @param balance the points they can spend
   * @param pointsOwed the points they owe because a refund took back points they had already spent;
   *     their next earnings pay these back first
   * @param lifetimePoints the points earned all time
   * @param lastActivityAt their last earn, bonus, redemption or adjustment
   * @param expiresAt when their balance expires without more activity
   * @param tierId their tier in force as of the last tier refresh
   * @param tierName its name
   * @param tierOverridden whether that tier is one staff set
   */
  public record MemberResponse(
      UUID userId,
      String name,
      String email,
      boolean accountActive,
      Instant joinedAt,
      Instant leftAt,
      int balance,
      int pointsOwed,
      int lifetimePoints,
      Instant lastActivityAt,
      Instant expiresAt,
      UUID tierId,
      String tierName,
      boolean tierOverridden) {

    static MemberResponse from(MemberSummary summary, boolean showEmail) {
      MemberListing member = summary.member();
      return new MemberResponse(
          member.userId(),
          member.name(),
          MemberEmails.shown(member.email(), showEmail),
          member.accountActive(),
          member.joinedAt(),
          member.leftAt(),
          member.balance(),
          member.pointsOwed(),
          member.lifetimePoints(),
          member.lastActivityAt(),
          summary.expiresAt(),
          member.tierId(),
          member.tierName(),
          member.tierOverridden());
    }
  }

  /**
   * One page of ledger rows as staff see them.
   *
   * @param transactions the rows, newest first
   * @param nextCursor pass as {@code cursor} for the next page; absent on the last page
   */
  public record LedgerPageResponse(List<LedgerLine> transactions, String nextCursor) {

    static LedgerPageResponse from(LedgerPage page, boolean owner) {
      LedgerPosition next = page.next();
      return new LedgerPageResponse(
          page.transactions().stream().map(row -> MemberEmails.shown(row, owner)).toList(),
          next == null ? null : PageCursor.write(next));
    }
  }

  /**
   * A manual adjustment.
   *
   * @param points the points to add (positive) or remove (negative); never zero, at most a million
   *     either way, and within the caller's limit
   * @param reason what the member is told, 1 to 255 characters
   * @param internalNote what only staff see, up to 1000 characters
   */
  public record AdjustmentRequest(
      @NotNull @Min(-1_000_000) @Max(1_000_000) Integer points,
      @NotBlank @Size(max = 255) String reason,
      @Size(max = 1000) String internalNote) {

    /** Zero points would change nothing, so they are refused. */
    @JsonIgnore
    @jakarta.validation.constraints.AssertTrue(
        message = "must not be zero: an adjustment adds or removes points")
    public boolean isPointsNotZero() {
      return points == null || points != 0;
    }
  }

  /**
   * The tier staff set for a member.
   *
   * @param tierId the tier, which must be switched on and not archived
   * @param until when it ends, in the future; absent for until cleared
   * @param note why, up to 255 characters
   */
  public record TierOverrideRequest(
      @NotNull UUID tierId, Instant until, @Size(max = 255) String note) {}
}
