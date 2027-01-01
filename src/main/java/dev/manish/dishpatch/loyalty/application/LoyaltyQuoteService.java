package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes;
import dev.manish.dishpatch.loyalty.application.ProgramReads.Program;
import dev.manish.dishpatch.loyalty.application.ProgramReads.RewardStanding;
import dev.manish.dishpatch.loyalty.application.ProgramReads.Standing;
import dev.manish.dishpatch.loyalty.domain.EarnBreakdown;
import dev.manish.dishpatch.loyalty.domain.EarnRules;
import dev.manish.dishpatch.loyalty.domain.LoyaltyOrder;
import dev.manish.dishpatch.loyalty.domain.OrderSnapshot;
import dev.manish.dishpatch.loyalty.domain.ProgramTerms;
import dev.manish.dishpatch.loyalty.domain.Reward;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyOrderRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyRewardRepository;
import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Works out the loyalty side of a priced cart for the order module's checkout quote (KAN-122). It
 * reads the same program, standing and catalog as member self-service ({@link ProgramReads}) and
 * the same rules as order placement ({@link EarnRules}, {@link Reward}, {@link ProgramTerms}), so a
 * quote and the saved order agree. Read-only: no member is made and nothing is counted.
 */
@Service
public class LoyaltyQuoteService implements LoyaltyQuotes {

  private static final Earn NOTHING = new Earn(0, List.of());

  private final ProgramReads reads;
  private final LoyaltyRewardRepository rewards;
  private final LoyaltyOrderRepository orders;

  /**
   * Creates the service.
   *
   * @param reads loads the program, the customer's standing and the catalog
   * @param rewards tells a reward that is not offered now from one that does not exist
   * @param orders tells whether an order would be the member's first
   */
  LoyaltyQuoteService(
      ProgramReads reads, LoyaltyRewardRepository rewards, LoyaltyOrderRepository orders) {
    this.reads = reads;
    this.rewards = rewards;
    this.orders = orders;
  }

  @Override
  @Transactional(readOnly = true)
  public Quote quote(QuoteRequest request) {
    Program program = reads.program();
    Money zero = Money.zero(request.subtotalAfterCoupon().currency());
    if (!program.settings().runsAt(request.locationId())) {
      return new Quote(
          false, null, List.of(), null, refused(request, Unavailable.PROGRAM_OFF, zero), NOTHING);
    }
    OrderSnapshot cart = cart(request, program.now());
    if (request.customerId() == null) {
      return new Quote(
          true,
          null,
          List.of(),
          null,
          refused(request, Unavailable.SIGN_IN_REQUIRED, zero),
          earn(program, cart, null, false));
    }
    Standing standing = reads.standing(program, request.customerId());
    MemberSummary member = summary(standing);
    if (standing.left()) {
      return new Quote(
          true,
          member,
          List.of(),
          null,
          refused(request, Unavailable.MEMBERSHIP_LEFT, zero),
          NOTHING);
    }
    List<RewardStanding> catalog = reads.rewards(program, standing, request.locationId());
    List<RewardOption> options =
        catalog.stream()
            .filter(reward -> !reward.hidden())
            .map(reward -> option(reward, cart))
            .toList();
    Selection selection = select(request, program.terms(), catalog, standing, cart, zero);
    Money discount = selection == null || selection.error() != null ? zero : selection.discount();
    OrderSnapshot paid =
        new OrderSnapshot(
            cart.locationId(),
            cart.zone(),
            cart.placedAt(),
            cart.subtotalAfterCoupon(),
            discount,
            cart.lines());
    return new Quote(
        true,
        member,
        options,
        payWithPoints(program.terms(), cart, standing.balance()),
        selection,
        earn(program, paid, standing, member.firstOrder()));
  }

  /**
   * A cart as the rules read it, before points or a reward take anything off.
   *
   * @param request the priced cart
   * @param now when it is read
   * @return the cart
   */
  static OrderSnapshot cart(QuoteRequest request, Instant now) {
    return new OrderSnapshot(
        request.locationId(),
        request.zone(),
        now,
        request.subtotalAfterCoupon(),
        Money.zero(request.subtotalAfterCoupon().currency()),
        request.lines().stream()
            .map(line ->
                new OrderSnapshot.Line(line.menuItemId(), line.quantity(), line.basePrice()))
            .toList());
  }

  /** What the order earns; a guest has no tier and no first-order bonus. */
  private Earn earn(Program program, OrderSnapshot order, Standing standing, boolean firstOrder) {
    EarnBreakdown breakdown =
        EarnRules.calculate(
            new EarnRules.Input(
                order,
                program.terms(),
                Optional.ofNullable(standing == null ? null : standing.tier()),
                reads.campaigns(program),
                standing != null && firstOrder));
    return earn(breakdown);
  }

  /**
   * What an order earns, as a quote and a placed order show it.
   *
   * @param breakdown the rules engine's breakdown
   * @return the same rows for the public API
   */
  static Earn earn(EarnBreakdown breakdown) {
    return new Earn(
        breakdown.total(),
        breakdown.rows().stream()
            .map(row -> new EarnRow(row.kind().name(), row.points(), row.campaignId(), row.label()))
            .toList());
  }

  private MemberSummary summary(Standing standing) {
    boolean firstOrder =
        standing.member() == null
            || !orders.existsByMemberIdAndStatusNot(
                standing.member().getId(), LoyaltyOrder.Status.REVERSED);
    return standing.tier() == null
        ? new MemberSummary(standing.balance(), null, null, null, standing.left(), firstOrder)
        : new MemberSummary(
            standing.balance(),
            standing.tier().id(),
            standing.tier().name(),
            standing.tier().earnMultiplier(),
            standing.left(),
            firstOrder);
  }

  private static RewardOption option(RewardStanding standing, OrderSnapshot cart) {
    Optional<Reward.Refusal> refusal =
        Optional.ofNullable(standing.refusal()).or(() -> standing.reward().orderRefusal(cart));
    Reward reward = standing.reward();
    return new RewardOption(
        reward.id(),
        reward.name(),
        standing.details().description(),
        standing.details().imageUrl(),
        reward.type().name(),
        reward.pointsCost(),
        refusal.isEmpty(),
        refusal.map(LoyaltyQuoteService::unavailable).orElse(null),
        reward.discount(cart));
  }

  private static PayWithPoints payWithPoints(ProgramTerms terms, OrderSnapshot cart, int balance) {
    if (!terms.pointsDiscountEnabled()) {
      return null;
    }
    int max = terms.maxRedeemable(cart.subtotalAfterCoupon(), balance);
    return new PayWithPoints(
        max,
        terms.valueOf(max, cart.subtotalAfterCoupon().currency()),
        terms.redeemPoints(),
        terms.redeemValue(),
        terms.minRedeemPoints());
  }

  /** What the customer chose and what it takes off, or {@code null} when they chose nothing. */
  private Selection select(
      QuoteRequest request,
      ProgramTerms terms,
      List<RewardStanding> catalog,
      Standing standing,
      OrderSnapshot cart,
      Money zero) {
    if (request.rewardId() == null && request.redeemPoints() == 0) {
      return null;
    }
    if (request.rewardId() != null && request.redeemPoints() != 0) {
      return refused(request, Unavailable.REWARD_AND_POINTS, zero);
    }
    if (request.rewardId() == null) {
      return terms
          .redemptionRefusal(request.redeemPoints(), cart.subtotalAfterCoupon(), standing.balance())
          .map(code -> refused(request, unavailable(code), zero))
          .orElseGet(() ->
              new Selection(
                  null,
                  request.redeemPoints(),
                  terms.valueOf(request.redeemPoints(), zero.currency()),
                  null));
    }
    Optional<RewardStanding> chosen =
        catalog.stream()
            .filter(reward -> reward.reward().id().equals(request.rewardId()))
            .findFirst();
    if (chosen.isEmpty()) {
      Unavailable why =
          rewards.findById(request.rewardId()).isPresent()
              ? Unavailable.NOT_AVAILABLE
              : Unavailable.REWARD_UNKNOWN;
      return refused(request, why, zero);
    }
    Reward reward = chosen.get().reward();
    return Optional.ofNullable(chosen.get().refusal())
        .or(() -> reward.orderRefusal(cart))
        .map(refusal -> refused(request, unavailable(refusal), zero))
        .orElseGet(() -> new Selection(reward.id(), 0, reward.discount(cart), null));
  }

  /** The customer's choice refused, or {@code null} when they chose nothing. */
  private static Selection refused(QuoteRequest request, Unavailable why, Money zero) {
    if (request.rewardId() == null && request.redeemPoints() == 0) {
      return null;
    }
    return new Selection(request.rewardId(), request.redeemPoints(), zero, why);
  }

  private static Unavailable unavailable(Reward.Refusal refusal) {
    return switch (refusal) {
      case NOT_AVAILABLE -> Unavailable.NOT_AVAILABLE;
      case WRONG_LOCATION -> Unavailable.WRONG_LOCATION;
      case SOLD_OUT -> Unavailable.SOLD_OUT;
      case TIER_REQUIRED -> Unavailable.TIER_REQUIRED;
      case MEMBER_LIMIT -> Unavailable.MEMBER_LIMIT;
      case NOT_ENOUGH_POINTS -> Unavailable.NOT_ENOUGH_POINTS;
      case BELOW_MIN_SUBTOTAL -> Unavailable.BELOW_MIN_SUBTOTAL;
      case NOTHING_TO_DISCOUNT -> Unavailable.NOTHING_TO_DISCOUNT;
    };
  }

  private static Unavailable unavailable(LoyaltyErrorCode code) {
    return switch (code) {
      case LOYALTY_POINTS_DISABLED -> Unavailable.POINTS_DISABLED;
      case LOYALTY_POINTS_NOT_POSITIVE -> Unavailable.POINTS_NOT_POSITIVE;
      case LOYALTY_POINTS_NOT_IN_BLOCKS -> Unavailable.POINTS_NOT_IN_BLOCKS;
      case LOYALTY_POINTS_BELOW_MINIMUM -> Unavailable.POINTS_BELOW_MINIMUM;
      case LOYALTY_INSUFFICIENT_POINTS -> Unavailable.NOT_ENOUGH_POINTS;
      case LOYALTY_POINTS_OVER_LIMIT -> Unavailable.POINTS_OVER_LIMIT;
      default ->
          throw new IllegalStateException("%s is not a reason to refuse points".formatted(code));
    };
  }
}
