package dev.manish.dishpatch.order.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes;
import dev.manish.dishpatch.order.application.OrderQueries;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.application.OrderRewards;
import dev.manish.dishpatch.order.application.OrderViewer;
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
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Uses a guest's points, a reward or a coupon on an order that staff took (KAN-499). */
@RestController
@RequestMapping("/api/v1/orders/{orderId}")
@PreAuthorize("hasRole('STAFF')")
public class OrderRewardsController {

  private final OrderRewards rewards;
  private final OrderQueries queries;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param rewards uses points and coupons and gives them back
   * @param queries reads the order after the change
   * @param managedLocations which locations each staff member works at
   */
  public OrderRewardsController(
      OrderRewards rewards, OrderQueries queries, ManagedLocations managedLocations) {
    this.rewards = rewards;
    this.queries = queries;
    this.managedLocations = managedLocations;
  }

  /**
   * What the guest of an order may use on it.
   *
   * @param orderId the order
   * @param accessToken the staff member
   * @return their points and rewards
   */
  @GetMapping("/rewards")
  @Operation(
      operationId = "getOrderRewards",
      summary = "See what the guest of an order may use on it",
      description =
          "The points of the account with the email on the order, how much of this order they may"
              + " pay with them, and the rewards, each with why it can't be used. Points that the"
              + " order uses already are spent, so they aren't counted.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "No such order at a location the caller works at",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public OrderRewardsResponse getOrderRewards(
      @PathVariable UUID orderId, @AuthenticationPrincipal Jwt accessToken) {
    return OrderRewardsResponse.of(
        rewards.offer(orderId, StaffMember.signedIn(accessToken, managedLocations)));
  }

  /**
   * Pays a part with the guest's points, or uses a reward, in place of what the order used.
   *
   * @param orderId the order
   * @param ifMatch the version of the order the staff member read
   * @param request the reward or the points
   * @param accessToken the staff member
   * @return the order as it is now
   */
  @PutMapping("/rewards")
  @Operation(
      operationId = "applyRewards",
      summary = "Use the guest's points or a reward on an order",
      description =
          "By the rules of the website: give either points or a reward. It replaces what the order"
              + " used before. Possible on an order that staff took, until somebody pays. The"
              + " points go back when the order is cancelled.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The order's new version"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such order at a location the caller works at",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "The guest has no account or too few points, the reward can't be used on this order, or"
              + " the order was paid, cancelled or handed over",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OrderResponse> applyRewards(
      @PathVariable UUID orderId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody UseRewardsRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    rewards.usePoints(orderId, request.choice(), IfMatch.require(ifMatch), staff);
    return changed(orderId, staff);
  }

  /**
   * Gives the points back that an order uses.
   *
   * @param orderId the order
   * @param ifMatch the version of the order the staff member read
   * @param accessToken the staff member
   * @return the order as it is now
   */
  @DeleteMapping("/rewards")
  @Operation(
      operationId = "returnRewards",
      summary = "Give the points back that an order uses",
      description = "Possible until somebody pays. An order that uses none stays as it is.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The order's new version"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such order at a location the caller works at",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The order was paid, cancelled or handed over",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OrderResponse> returnRewards(
      @PathVariable UUID orderId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    rewards.removePoints(orderId, IfMatch.require(ifMatch), staff);
    return changed(orderId, staff);
  }

  /**
   * Uses a coupon, in place of the one the order has.
   *
   * @param orderId the order
   * @param ifMatch the version of the order the staff member read
   * @param request the code
   * @param accessToken the staff member
   * @return the order as it is now
   */
  @PutMapping("/coupon")
  @Operation(
      operationId = "applyCoupon",
      summary = "Use a coupon on an order",
      description =
          "By the rules of the website, before tax and before points. Possible on an order that"
              + " staff took, until somebody pays. The use goes back when the order is cancelled.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The order's new version"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such order at a location the caller works at",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description =
          "The problem's code says why the coupon doesn't count, or the order was paid, cancelled"
              + " or handed over",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OrderResponse> applyCoupon(
      @PathVariable UUID orderId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @Valid @RequestBody UseCouponRequest request,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    rewards.useCoupon(orderId, request.code(), IfMatch.require(ifMatch), staff);
    return changed(orderId, staff);
  }

  /**
   * Takes the coupon off an order.
   *
   * @param orderId the order
   * @param ifMatch the version of the order the staff member read
   * @param accessToken the staff member
   * @return the order as it is now
   */
  @DeleteMapping("/coupon")
  @Operation(
      operationId = "removeCoupon",
      summary = "Take the coupon off an order",
      description = "Possible until somebody pays. An order without one stays as it is.")
  @IfMatchResponses
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      headers = @Header(name = HttpHeaders.ETAG, description = "The order's new version"),
      content = @Content(schema = @Schema(implementation = OrderResponse.class)))
  @ApiResponse(
      responseCode = "404",
      description = "No such order at a location the caller works at",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The order was paid, cancelled or handed over",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OrderResponse> removeCoupon(
      @PathVariable UUID orderId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    rewards.removeCoupon(orderId, IfMatch.require(ifMatch), staff);
    return changed(orderId, staff);
  }

  private ResponseEntity<OrderResponse> changed(UUID orderId, StaffMember staff) {
    Detail detail = queries.detail(new OrderViewer.Staff(staff), orderId);
    return ResponseEntity.ok()
        .eTag(IfMatch.etag(detail.version()).formattedTag())
        .body(OrderResponse.of(detail));
  }

  /**
   * What a guest uses: one of the two.
   *
   * @param rewardId the reward
   * @param points the points to pay with
   */
  @Schema(name = "UseRewardsRequest")
  public record UseRewardsRequest(
      @Schema(description = "A reward of the program; not together with points") UUID rewardId,
      @Schema(example = "200", description = "Points to pay with; not together with a reward")
          @Positive Integer points) {

    /** Only one of them comes off an order. */
    @JsonIgnore
    @AssertTrue(
        message = "give either the rewardId of a reward or the points to pay with, and not both")
    public boolean isOneChoice() {
      return (rewardId == null) != (points == null);
    }

    OrderRewards.Choice choice() {
      return new OrderRewards.Choice(rewardId, points);
    }
  }

  /**
   * A coupon a guest has.
   *
   * @param code its code, in any case
   */
  @Schema(name = "UseCouponRequest")
  public record UseCouponRequest(
      @Schema(example = "SAVE10") @NotBlank @Size(max = MAX_CODE) String code) {

    private static final int MAX_CODE = 64;
  }

  /**
   * What the guest of an order may use on it.
   *
   * @param enabled whether the program runs at the location
   * @param points the points the guest has left; absent without an account or when the program is
   *     off
   * @param tier their tier's name; absent for none
   * @param left whether they left the program
   * @param payWithPoints how much of the order they may pay with points; absent when the program
   *     has no such thing
   * @param rewards the rewards, the best placed first
   */
  public record OrderRewardsResponse(
      boolean enabled,
      @Schema(description = "Absent without an account or when the program is off") Integer points,
      String tier,
      boolean left,
      OrderPayWithPoints payWithPoints,
      List<OrderRewardOption> rewards) {

    static OrderRewardsResponse of(LoyaltyQuotes.Quote quote) {
      LoyaltyQuotes.MemberSummary member = quote.member();
      return new OrderRewardsResponse(
          quote.enabled(),
          member == null ? null : member.balance(),
          member == null ? null : member.tierName(),
          member != null && member.left(),
          quote.payWithPoints() == null ? null : OrderPayWithPoints.of(quote.payWithPoints()),
          quote.rewards().stream().map(OrderRewardOption::of).toList());
    }
  }

  /**
   * How much of an order its guest may pay with points.
   *
   * @param maxPoints the most points; zero when they have too few
   * @param maxDiscount what those take off
   * @param blockPoints points are used in whole blocks of this many
   * @param blockValue what one block takes off
   * @param minPoints the fewest points
   */
  public record OrderPayWithPoints(
      int maxPoints,
      BigDecimal maxDiscount,
      int blockPoints,
      BigDecimal blockValue,
      int minPoints) {

    static OrderPayWithPoints of(LoyaltyQuotes.PayWithPoints pay) {
      return new OrderPayWithPoints(
          pay.maxPoints(),
          pay.maxDiscount().amount(),
          pay.redeemPoints(),
          pay.redeemValue(),
          pay.minRedeemPoints());
    }
  }

  /**
   * A reward.
   *
   * @param id the reward
   * @param name what it is called
   * @param points what it costs
   * @param available whether this order can use it
   * @param reason why not; absent when it can
   * @param discount what it takes off this order
   */
  public record OrderRewardOption(
      UUID id,
      String name,
      int points,
      boolean available,
      LoyaltyQuotes.Unavailable reason,
      BigDecimal discount) {

    static OrderRewardOption of(LoyaltyQuotes.RewardOption reward) {
      return new OrderRewardOption(
          reward.id(),
          reward.name(),
          reward.pointsCost(),
          reward.available(),
          reward.reason(),
          reward.discount().amount());
    }
  }
}
