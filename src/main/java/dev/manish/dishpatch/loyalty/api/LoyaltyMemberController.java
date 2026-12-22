package dev.manish.dishpatch.loyalty.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.loyalty.application.LoyaltyMembership;
import dev.manish.dishpatch.loyalty.application.LoyaltyMembership.HistoryEntry;
import dev.manish.dishpatch.loyalty.application.LoyaltyMembership.HistoryPage;
import dev.manish.dishpatch.loyalty.application.LoyaltyMembership.MemberReward;
import dev.manish.dishpatch.loyalty.application.LoyaltyMembership.MemberRewards;
import dev.manish.dishpatch.loyalty.application.LoyaltyMembership.MemberView;
import dev.manish.dishpatch.loyalty.application.LoyaltyMembership.Status;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LoyaltyReward;
import dev.manish.dishpatch.loyalty.domain.Reward;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.Month;
import java.time.MonthDay;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The signed-in customer's own loyalty account (KAN-125): points, tier and progress, history, the
 * rewards they can buy, and joining or leaving. Each customer sees only their own; staff accounts
 * have none.
 */
@RestController
@RequestMapping(LoyaltyMemberController.PATH)
@PreAuthorize("hasRole('CUSTOMER')")
public class LoyaltyMemberController {

  /** The customer's own account. */
  static final String PATH = LoyaltySettingsController.PATH + "/me";

  private static final int DEFAULT_SIZE = 20;
  private static final int MAX_SIZE = 100;

  private final LoyaltyMembership membership;

  /**
   * Creates the controller.
   *
   * @param membership the customer's side of the program
   */
  public LoyaltyMemberController(LoyaltyMembership membership) {
    this.membership = membership;
  }

  /**
   * Reads the customer's points, tier and progress.
   *
   * @param accessToken the caller's access token, whose subject is the user id
   * @return their standing; zeros before they first earn
   */
  @GetMapping
  @Operation(operationId = "getMyLoyalty", summary = "Read the signed-in customer's loyalty")
  @ApiResponse(responseCode = "200", description = "OK")
  public MemberView me(@AuthenticationPrincipal Jwt accessToken) {
    return membership.me(userId(accessToken));
  }

  /**
   * Joins the program, or joins again after leaving.
   *
   * @param accessToken the caller's access token
   * @return their standing after joining
   */
  @PostMapping("/join")
  @Operation(operationId = "joinLoyalty", summary = "Join the loyalty program")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "The account no longer exists",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public MemberView join(@AuthenticationPrincipal Jwt accessToken) {
    return membership.join(userId(accessToken));
  }

  /**
   * Leaves the program: the balance and history stay, but nothing is earned or redeemed until the
   * customer joins again.
   *
   * @param accessToken the caller's access token
   * @return their standing after leaving
   */
  @PostMapping("/leave")
  @Operation(operationId = "leaveLoyalty", summary = "Leave the loyalty program")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "The account no longer exists",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public MemberView leave(@AuthenticationPrincipal Jwt accessToken) {
    return membership.leave(userId(accessToken));
  }

  /**
   * Sets the customer's birthday, for birthday bonuses. Only the month and day are kept.
   *
   * @param accessToken the caller's access token
   * @param request the month and day
   * @return their standing with the birthday
   */
  @PutMapping("/birthday")
  @Operation(
      operationId = "setMyLoyaltyBirthday",
      summary = "Set the signed-in customer's birthday")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "400",
      description = "The month or day is missing or not a date",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "404",
      description = "The account no longer exists",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public MemberView setBirthday(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody BirthdayRequest request) {
    return membership.setBirthday(userId(accessToken), MonthDay.of(request.month(), request.day()));
  }

  /**
   * Pages the customer's points history, newest first.
   *
   * @param accessToken the caller's access token
   * @param type the kinds of change to include; none for every kind
   * @param cursor the previous page's {@code nextCursor}, for the next page
   * @param size the most rows on the page
   * @return one page
   */
  @GetMapping("/transactions")
  @Operation(
      operationId = "listMyLoyaltyTransactions",
      summary = "Page the signed-in customer's points history, newest first")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "400",
      description = "The cursor, size or type is not valid",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public TransactionPageResponse transactions(
      @AuthenticationPrincipal Jwt accessToken,
      @Parameter(description = "Kinds of change to include; none for every kind")
          @RequestParam(required = false)
          Set<LedgerEntry.Type> type,
      @Parameter(description = "The previous page's nextCursor")
          @RequestParam(required = false)
          @Size(max = 200) String cursor,
      @Parameter(description = "The most rows on the page")
          @RequestParam(defaultValue = "" + DEFAULT_SIZE)
          @Min(1) @Max(MAX_SIZE) int size) {
    HistoryPage page =
        membership.history(
            userId(accessToken),
            type == null ? Set.of() : type,
            cursor == null ? null : PageCursor.position(cursor),
            size);
    return new TransactionPageResponse(
        page.entries(), page.next() == null ? null : PageCursor.write(page.next()));
  }

  /**
   * Lists the rewards the customer can see, with whether each is unlocked for them.
   *
   * @param accessToken the caller's access token
   * @param locationId the location they order from; without one, rewards offered at some locations
   *     only are listed and marked
   * @return the catalog
   */
  @GetMapping("/rewards")
  @Operation(
      operationId = "listMyLoyaltyRewards",
      summary = "List the rewards the signed-in customer can see")
  @ApiResponse(responseCode = "200", description = "OK")
  public MemberRewardsResponse rewards(
      @AuthenticationPrincipal Jwt accessToken,
      @Parameter(description = "The location the customer orders from")
          @RequestParam(required = false)
          UUID locationId) {
    return MemberRewardsResponse.from(membership.rewards(userId(accessToken), locationId));
  }

  private static UUID userId(Jwt accessToken) {
    return UUID.fromString(accessToken.getSubject());
  }

  /**
   * A birthday without the year.
   *
   * @param month the month, 1 to 12
   * @param day the day of the month; February 29 is allowed
   */
  public record BirthdayRequest(
      @NotNull @Min(1) @Max(12) Integer month, @NotNull @Min(1) @Max(31) Integer day) {

    /** The day exists in the month, in a leap year for February 29. */
    @JsonIgnore
    @jakarta.validation.constraints.AssertTrue(
        message = "must be a day of the month: day is past the month's last day")
    public boolean isDayOfTheMonth() {
      return month == null
          || day == null
          || month < 1
          || month > 12
          || day <= Month.of(month).maxLength();
    }
  }

  /**
   * One page of history.
   *
   * @param transactions the rows, newest first
   * @param nextCursor pass as {@code cursor} for the next page; absent on the last page
   */
  public record TransactionPageResponse(List<HistoryEntry> transactions, String nextCursor) {}

  /**
   * The catalog as the customer sees it.
   *
   * @param programEnabled whether the program is on, at the location asked for if any
   * @param status where the customer stands; the list is empty after they leave
   * @param balance their points
   * @param rewards the rewards, in display order
   */
  public record MemberRewardsResponse(
      boolean programEnabled, Status status, int balance, List<MemberRewardResponse> rewards) {

    static MemberRewardsResponse from(MemberRewards catalog) {
      return new MemberRewardsResponse(
          catalog.programEnabled(),
          catalog.status(),
          catalog.balance(),
          catalog.rewards().stream().map(MemberRewardResponse::from).toList());
    }
  }

  /**
   * A reward and whether the customer may buy it now.
   *
   * @param id the reward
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
   * @param minTierId the tier it needs
   * @param minTierName that tier's name
   * @param locationIds the locations it is offered at; empty for every location
   * @param limitedToSomeLocations true when no location was asked for and it is offered at some
   *     locations only
   * @param endsAt when it stops being offered
   * @param unlocked whether the customer may buy it now
   * @param reason why not; absent when unlocked
   * @param pointsNeeded the points still needed for it; zero when the balance is enough
   */
  public record MemberRewardResponse(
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
      String minTierName,
      List<UUID> locationIds,
      boolean limitedToSomeLocations,
      Instant endsAt,
      boolean unlocked,
      Reward.Refusal reason,
      int pointsNeeded) {

    static MemberRewardResponse from(MemberReward reward) {
      LoyaltyReward.Details details = reward.details();
      // skipcq: JAVA-W1035 a record with many fields, not a class of static members
      return new MemberRewardResponse(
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
          reward.minTierName() == null ? null : details.minTierId(),
          reward.minTierName(),
          details.locationIds().stream().sorted().toList(),
          reward.limitedToSomeLocations(),
          details.endsAt(),
          reward.unlocked(),
          reward.reason(),
          reward.pointsNeeded());
    }
  }
}
