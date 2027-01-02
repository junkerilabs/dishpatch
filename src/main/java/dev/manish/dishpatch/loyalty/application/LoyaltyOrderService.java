package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.LoyaltyOrders;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes.Quote;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes.QuoteRequest;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes.RewardOption;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes.Selection;
import dev.manish.dishpatch.loyalty.domain.EarnBreakdown;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry.Source;
import dev.manish.dishpatch.loyalty.domain.LedgerPosting;
import dev.manish.dishpatch.loyalty.domain.LoyaltyMember;
import dev.manish.dishpatch.loyalty.domain.LoyaltyOrder;
import dev.manish.dishpatch.loyalty.domain.LoyaltyOrder.Status;
import dev.manish.dishpatch.loyalty.domain.LoyaltySettings;
import dev.manish.dishpatch.loyalty.domain.OrderSnapshot;
import dev.manish.dishpatch.loyalty.infrastructure.LedgerEntryRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyMemberRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyOrderRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyRewardRepository;
import dev.manish.dishpatch.loyalty.infrastructure.MemberBalances;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Spends, earns, takes back and gives back points on orders (KAN-123, KAN-124, BR-015), through
 * {@link LoyaltyLedger} only.
 *
 * <p>Locks, always in this order so two calls never wait on each other: an order's loyalty record,
 * then the member, then a reward. Placement locks the member before it reads their balance or
 * decides whether this is their first order, so two orders at once take turns and only one can be
 * the first; it locks the chosen reward before counting its redemptions, so two members at once
 * cannot both buy the last one. It then asks {@link LoyaltyQuotes} with the same request, so the
 * order spends and promises exactly what the checkout quote showed.
 *
 * <p>Reversal rows point at the rows they reverse. The order's record keeps the share of its money
 * that went back, so each refund takes only what earlier ones left and a repeat takes nothing
 * (V777).
 */
@Service
public class LoyaltyOrderService implements LoyaltyOrders {

  private static final Set<LedgerEntry.Type> EARNED =
      EnumSet.of(
          LedgerEntry.Type.EARN, LedgerEntry.Type.CAMPAIGN_BONUS, LedgerEntry.Type.SIGNUP_BONUS);
  private static final Set<LedgerEntry.Type> SPENT = EnumSet.of(LedgerEntry.Type.REDEEM);

  private static final String PAID_WITH_POINTS = "Paid with points";
  private static final String WELCOME_BONUS = "Welcome bonus";
  private static final String OWED_PAID = "Points owed from a refunded order";

  /** Tells apart what an order's returned points paid back from what its earned points did. */
  private static final String RETURNED = "returned";

  private static final String TAKEN_BACK = "Taken off the order";
  private static final String CANCELLED = "Order cancelled";
  private static final String REFUNDED = "Order refunded";

  private final ProgramReads reads;
  private final LoyaltyQuotes quotes;
  private final LoyaltyLedger ledger;
  private final MemberBalances balances;
  private final LoyaltyMemberRepository members;
  private final LoyaltyRewardRepository rewards;
  private final LoyaltyOrderRepository orders;
  private final LedgerEntryRepository entries;
  private final TierRefresh tiers;

  /**
   * Creates the service.
   *
   * @param reads reads the program
   * @param quotes works out what a choice takes off and what an order earns
   * @param ledger posts points
   * @param balances makes and locks members, and reads and moves their points owed
   * @param members reads whether a member left the program
   * @param rewards locks a chosen reward
   * @param orders keeps loyalty's record of each order
   * @param entries finds an order's rows still to reverse
   * @param tiers refreshes a member's tier once their points moved
   */
  LoyaltyOrderService(
      ProgramReads reads,
      LoyaltyQuotes quotes,
      LoyaltyLedger ledger,
      MemberBalances balances,
      LoyaltyMemberRepository members,
      LoyaltyRewardRepository rewards,
      LoyaltyOrderRepository orders,
      LedgerEntryRepository entries,
      TierRefresh tiers) {
    this.reads = reads;
    this.quotes = quotes;
    this.ledger = ledger;
    this.balances = balances;
    this.members = members;
    this.rewards = rewards;
    this.orders = orders;
    this.entries = entries;
    this.tiers = tiers;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public Placed place(OrderLoyalty request) {
    Placed none = Placed.none(request.subtotalAfterCoupon());
    boolean chose = request.rewardId() != null || request.redeemPoints() != 0;
    LoyaltySettings settings = reads.program().settings();
    if (request.customerId() == null || !settings.runsAt(request.locationId())) {
      if (chose) {
        refuseInvalid(request, quotes.quote(quoteRequest(request)));
      }
      return none;
    }
    UUID memberId =
        balances
            .memberFor(request.customerId())
            .orElseThrow(() ->
                new DomainException(
                    LoyaltyErrorCode.LOYALTY_MEMBER_NOT_FOUND,
                    "No user %s to make a member of.".formatted(request.customerId())));
    balances.lock(memberId);
    // Under the member lock, so a repeat waits for the first call and returns what it recorded.
    Optional<LoyaltyOrder> placed = orders.findByOrderId(request.orderId());
    if (placed.isPresent()) {
      if (chose && placed.get().getStatus() == Status.EARNED) {
        throw new DomainException(
            LoyaltyErrorCode.LOYALTY_ORDER_EARNED,
            "This order earned its points already, so none are spent on it now.");
      }
      return placedAgain(placed.get());
    }
    if (request.rewardId() != null) {
      rewards.findLockedById(request.rewardId());
    }
    Quote quote = quotes.quote(quoteRequest(request));
    refuseInvalid(request, quote);
    if (!quote.enabled() || quote.member() == null || quote.member().left()) {
      return none;
    }
    Selection selection = quote.selection();
    Money discount = selection == null ? none.discount() : selection.discount();
    int spent = spend(request, memberId, quote);
    orders.saveAndFlush(
        LoyaltyOrder.place(
            new LoyaltyOrder.Placement(
                request.orderId(),
                memberId,
                request.locationId(),
                breakdown(quote.earn()),
                settings.getSignupBonus(),
                quote.member().firstOrder(),
                spent,
                request.rewardId(),
                discount)));
    return new Placed(discount, spent, request.rewardId(), quote.earn());
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public int withdraw(UUID orderId) {
    Optional<LoyaltyOrder> found =
        orders.findLockedByOrderId(orderId).filter(order -> order.getStatus() != Status.REVERSED);
    if (found.isEmpty()) {
      return 0;
    }
    UUID memberId = found.get().getMemberId();
    balances.lock(memberId);
    int restored = restoreSpent(memberId, orderId, Source.ORDER, orderId, TAKEN_BACK, true);
    // One that earned stays known, so that it doesn't earn twice and a cancel takes that back.
    if (found.get().getStatus() == Status.PLACED) {
      orders.delete(found.get());
      orders.flush();
    }
    return restored;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<Money> reprice(OrderLoyalty request) {
    return lockedWithPoints(request.orderId())
        .flatMap(order -> {
          Optional<Money> discount = discountNow(order, request, reads.program());
          discount
              .filter(off -> order.getStatus() == Status.PLACED)
              .ifPresent(off -> promiseAgain(order, request, off));
          return discount;
        });
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void repriceEarning(OrderLoyalty request) {
    lockedWithPoints(request.orderId())
        .filter(order -> order.getStatus() == Status.PLACED)
        .ifPresent(order -> promiseAgain(order, request, order.getLoyaltyDiscount()));
  }

  /** An order that spent points and still keeps them spent, with its member locked. */
  private Optional<LoyaltyOrder> lockedWithPoints(UUID orderId) {
    Optional<LoyaltyOrder> found =
        orders
            .findLockedByOrderId(orderId)
            .filter(order -> order.getStatus() != Status.REVERSED && order.getPointsRedeemed() > 0);
    found.ifPresent(order -> balances.lock(order.getMemberId()));
    return found;
  }

  /** Records again what an order will earn, on what is paid after the loyalty discount. */
  private void promiseAgain(LoyaltyOrder order, OrderLoyalty request, Money discount) {
    // Before the quote, which would take the order for an earlier one of the same member.
    orders.delete(order);
    orders.flush();
    Quote quote =
        quotes.quote(
            new QuoteRequest(
                members.findById(order.getMemberId()).orElseThrow().getUserId(),
                request.locationId(),
                request.zone(),
                request.lines(),
                request.subtotalAfterCoupon().minus(discount),
                null,
                0));
    orders.saveAndFlush(
        LoyaltyOrder.place(
            new LoyaltyOrder.Placement(
                order.getOrderId(),
                order.getMemberId(),
                order.getLocationId(),
                breakdown(quote.earn()),
                order.getSignupBonus(),
                order.isFirstOrder(),
                order.getPointsRedeemed(),
                order.getRewardId().orElse(null),
                discount)));
  }

  /** What points or a reward that are spent already take off the order as it is now. */
  private Optional<Money> discountNow(
      LoyaltyOrder order, OrderLoyalty request, ProgramReads.Program program) {
    Money base = request.subtotalAfterCoupon();
    int points = order.getPointsRedeemed();
    if (order.getRewardId().isEmpty()) {
      // With nothing but these points, the program's share of the order is the only limit.
      return program.terms().maxRedeemable(base, points) == points
          ? Optional.of(order.getLoyaltyDiscount())
          : Optional.empty();
    }
    OrderSnapshot cart = LoyaltyQuoteService.cart(quoteRequest(request), program.now());
    return rewards
        .findById(order.getRewardId().get())
        .map(row -> row.toReward(null))
        .filter(reward -> reward.orderRefusal(cart).isEmpty())
        .map(reward -> reward.discount(cart));
  }

  @Override
  @Transactional
  public Earned earn(UUID orderId) {
    Optional<LoyaltyOrder> found =
        orders.findLockedByOrderId(orderId).filter(order -> order.getStatus() == Status.PLACED);
    if (found.isEmpty()) {
      return Earned.NONE;
    }
    LoyaltyOrder order = found.get();
    UUID memberId = order.getMemberId();
    balances.lock(memberId);
    if (members.findById(memberId).map(LoyaltyMember::hasLeft).orElse(true)) {
      return Earned.NONE;
    }
    int earned = 0;
    for (EarnBreakdown.Row row : order.getEarnBreakdown().rows()) {
      LedgerPosting posting =
          LedgerPosting.of(memberId, type(row.kind()), row.points(), Source.ORDER, orderId)
              .withOrder(orderId)
              .withReason(row.label(), null);
      if (row.campaignId() != null) {
        posting = posting.withKey(row.campaignId().toString()).withCampaign(row.campaignId());
      }
      ledger.post(posting);
      earned += row.points();
    }
    earned += signupBonus(order, earned);
    if (order.getRefundedShare().signum() > 0) {
      // A part of the order was refunded before it earned, so it keeps the rest only.
      earned -=
          takeBack(
                  order, BigDecimal.ZERO, order.getRefundedShare(), Source.ORDER, orderId, REFUNDED)
              .pointsTakenBack();
    }
    final int recovered = recoverOwed(memberId, orderId, Source.ORDER, orderId, "", earned);
    order.earned();
    orders.saveAndFlush(order);
    tiers.refreshMember(memberId);
    return new Earned(earned, recovered);
  }

  @Override
  @Transactional
  public Reversed cancel(UUID orderId) {
    return reverse(orderId, Source.ORDER, orderId, BigDecimal.ONE, true, CANCELLED);
  }

  @Override
  @Transactional
  public Reversed refund(
      UUID orderId, UUID refundId, BigDecimal refundedShare, boolean giveBackSpent) {
    return reverse(orderId, Source.REFUND, refundId, refundedShare, giveBackSpent, REFUNDED);
  }

  /**
   * Gives back what the order spent, when asked, and then takes back the share of what it earned
   * that is not taken back yet (BR-015). Spent points go back first, so the take-back can use them
   * before anything becomes owed.
   */
  private Reversed reverse(
      UUID orderId,
      Source source,
      UUID sourceId,
      BigDecimal share,
      boolean restore,
      String reason) {
    Optional<LoyaltyOrder> found = orders.findLockedByOrderId(orderId);
    if (found.isEmpty()) {
      return Reversed.NONE;
    }
    LoyaltyOrder order = found.get();
    UUID memberId = order.getMemberId();
    balances.lock(memberId);
    int restored = restore ? restoreSpent(memberId, orderId, source, sourceId, reason, false) : 0;
    if (order.getStatus() == Status.REVERSED || share.compareTo(order.getRefundedShare()) <= 0) {
      return new Reversed(0, 0, restored);
    }
    Reversed taken = Reversed.NONE;
    if (order.getStatus() == Status.EARNED) {
      taken = takeBack(order, order.getRefundedShare(), share, source, sourceId, reason);
    }
    order.takenBack(share, taken.pointsOwed());
    orders.saveAndFlush(order);
    if (taken.pointsTakenBack() > 0) {
      tiers.refreshMember(memberId);
    }
    return new Reversed(taken.pointsTakenBack(), taken.pointsOwed(), restored);
  }

  /** Takes back what an order earned, from the share that went back before to the one now. */
  private Reversed takeBack(
      LoyaltyOrder order,
      BigDecimal before,
      BigDecimal now,
      Source source,
      UUID sourceId,
      String reason) {
    UUID memberId = order.getMemberId();
    int balance = points(memberId).balance();
    int taken = 0;
    int owed = 0;
    int bonusOwed = 0;
    for (LedgerEntry earned : bonusFirst(entries.findOfOrder(order.getOrderId(), EARNED))) {
      int part =
          LoyaltyOrder.shareOf(earned.getPoints(), now)
              - LoyaltyOrder.shareOf(earned.getPoints(), before);
      int take = Math.min(balance, part);
      boolean bonus = earned.getType() == LedgerEntry.Type.SIGNUP_BONUS;
      if (take > 0) {
        LedgerEntry.Type type =
            bonus ? LedgerEntry.Type.SIGNUP_BONUS_REVERSAL : LedgerEntry.Type.EARN_REVERSAL;
        ledger.post(
            reversal(earned, type, -take, source, sourceId, reason)
                // One cause may take from a row twice, such as at the earning and at a cancel.
                .withKey("%s %s".formatted(earned.getId(), now.toPlainString()))
                .withCampaign(earned.getCampaignId().orElse(null)));
        balance -= take;
        taken += take;
      }
      owed += part - take;
      if (bonus) {
        bonusOwed += part - take;
      }
    }
    if (owed > 0) {
      balances.addOwed(memberId, owed, bonusOwed);
    }
    return new Reversed(taken, owed, 0);
  }

  /**
   * Gives back the points an order spent, and says how many. An order that is not cancelled may
   * spend and give back again, so what its points paid back is told apart by the row they are from.
   */
  private int restoreSpent(
      UUID memberId, UUID orderId, Source source, UUID sourceId, String reason, boolean again) {
    int restored = 0;
    String key = RETURNED;
    for (LedgerEntry spent : entries.findUnreversed(orderId, SPENT)) {
      ledger.post(
          reversal(
                  spent,
                  LedgerEntry.Type.REDEEM_REVERSAL,
                  -spent.getPoints(),
                  source,
                  sourceId,
                  reason)
              .withReward(spent.getRewardId().orElse(null)));
      restored -= spent.getPoints();
      if (again) {
        key = "%s %s".formatted(RETURNED, spent.getId());
      }
    }
    // While these points were out of reach, an earlier order's refund may have left some of its
    // own owed; they come out of what just came back (KAN-331).
    if (recoverOwed(memberId, orderId, source, sourceId, key, restored) > 0) {
      tiers.refreshMember(memberId);
    }
    return restored;
  }

  /** Posts the points the order spends, if any, and says how many. */
  private int spend(OrderLoyalty request, UUID memberId, Quote quote) {
    Selection selection = quote.selection();
    if (selection == null) {
      return 0;
    }
    LedgerPosting posting;
    int points;
    if (selection.rewardId() == null) {
      points = selection.redeemPoints();
      posting =
          LedgerPosting.of(
                  memberId, LedgerEntry.Type.REDEEM, -points, Source.ORDER, request.orderId())
              .withReason(PAID_WITH_POINTS, null);
    } else {
      // A reward that can be used is listed in the quote, with its cost.
      RewardOption reward =
          quote.rewards().stream()
              .filter(option -> option.id().equals(selection.rewardId()))
              .findFirst()
              .orElseThrow();
      points = reward.pointsCost();
      posting =
          LedgerPosting.of(
                  memberId, LedgerEntry.Type.REDEEM, -points, Source.ORDER, request.orderId())
              .withReward(reward.id())
              .withReason(reward.name(), null);
    }
    // Empty for the first time. An order at a till may spend again after it gave points back.
    int before = entries.countByOrderIdAndEntryType(request.orderId(), LedgerEntry.Type.REDEEM);
    ledger.post(
        posting.withKey(before == 0 ? "" : "%d".formatted(before)).withOrder(request.orderId()));
    return points;
  }

  /**
   * Pays the signup bonus with the member's first earning order, once per member: a bonus taken
   * back with its order is not paid again. It is the bonus the program offered when the order was
   * placed, like the rest of what the order earns (KAN-280).
   */
  private int signupBonus(LoyaltyOrder order, int earned) {
    int bonus = order.getSignupBonus();
    if (earned == 0 || bonus == 0) {
      return 0;
    }
    UUID memberId = order.getMemberId();
    LedgerPosting posting =
        LedgerPosting.of(memberId, LedgerEntry.Type.SIGNUP_BONUS, bonus, Source.MEMBER, memberId)
            .withOrder(order.getOrderId())
            .withReason(WELCOME_BONUS, null);
    if (entries.findByKey(posting.key()).isPresent()) {
      return 0;
    }
    ledger.post(posting);
    return bonus;
  }

  /**
   * Pays back points the member owes from what the order just earned (BR-015) or gave back
   * (KAN-331).
   */
  private int recoverOwed(
      UUID memberId, UUID orderId, Source source, UUID sourceId, String key, int available) {
    MemberBalances.Points owed = points(memberId);
    // Points owed from earns count toward the tier and are paid back first; the signup bonus
    // share leaves the qualifying points alone, as the bonus never counted toward a tier.
    int qualifying = Math.min(owed.owed() - owed.bonusOwed(), available);
    int bonus = Math.min(owed.bonusOwed(), available - qualifying);
    if (qualifying > 0) {
      ledger.post(
          LedgerPosting.of(memberId, LedgerEntry.Type.OWED_RECOVERY, -qualifying, source, sourceId)
              .withKey(key)
              .withOrder(orderId)
              .withReason(OWED_PAID, null));
    }
    if (bonus > 0) {
      ledger.post(
          LedgerPosting.of(
                  memberId, LedgerEntry.Type.SIGNUP_BONUS_REVERSAL, -bonus, source, sourceId)
              .withKey(key)
              .withOrder(orderId)
              .withReason(OWED_PAID, null));
    }
    if (qualifying + bonus > 0) {
      balances.addOwed(memberId, -(qualifying + bonus), -bonus);
    }
    return qualifying + bonus;
  }

  /**
   * The order's earned rows with its signup bonus first, so a balance too small for all of them
   * leaves owed the rows that count toward a tier, and the order of rows posted together is fixed.
   */
  private static List<LedgerEntry> bonusFirst(List<LedgerEntry> earned) {
    return earned.stream()
        .sorted(
            Comparator.comparing(
                (LedgerEntry entry) -> entry.getType() != LedgerEntry.Type.SIGNUP_BONUS))
        .toList();
  }

  /** What an order placed before recorded, for a repeated call. */
  private static Placed placedAgain(LoyaltyOrder order) {
    return new Placed(
        order.getLoyaltyDiscount(),
        order.getPointsRedeemed(),
        order.getRewardId().orElse(null),
        LoyaltyQuoteService.earn(order.getEarnBreakdown()));
  }

  private MemberBalances.Points points(UUID memberId) {
    return balances
        .points(memberId)
        .orElseThrow(() ->
            new IllegalStateException("Member %s disappeared while locked".formatted(memberId)));
  }

  private static LedgerPosting reversal(
      LedgerEntry original,
      LedgerEntry.Type type,
      int points,
      Source source,
      UUID sourceId,
      String reason) {
    UUID orderId = original.getOrderId().orElseThrow();
    return LedgerPosting.of(original.getMemberId(), type, points, source, sourceId)
        .withKey(original.getId().toString())
        .withOrder(orderId)
        .reversing(original.getId())
        .withReason(reason, null);
  }

  private static QuoteRequest quoteRequest(OrderLoyalty request) {
    return new QuoteRequest(
        request.customerId(),
        request.locationId(),
        request.zone(),
        request.lines(),
        request.subtotalAfterCoupon(),
        request.rewardId(),
        request.redeemPoints());
  }

  private static EarnBreakdown breakdown(LoyaltyQuotes.Earn earn) {
    return new EarnBreakdown(
        earn.rows().stream()
            .map(row ->
                new EarnBreakdown.Row(
                    EarnBreakdown.Kind.valueOf(row.kind()),
                    row.points(),
                    row.campaignId(),
                    row.label()))
            .toList());
  }

  private static LedgerEntry.Type type(EarnBreakdown.Kind kind) {
    return switch (kind) {
      case EARN -> LedgerEntry.Type.EARN;
      case CAMPAIGN_BONUS -> LedgerEntry.Type.CAMPAIGN_BONUS;
    };
  }

  /** Refuses an order whose choice the quote could not use; a quote only reports it. */
  private static void refuseInvalid(OrderLoyalty request, Quote quote) {
    Selection selection = quote.selection();
    if (selection == null || selection.error() == null) {
      return;
    }
    throw new DomainException(
        selection.error().errorCode(),
        "The loyalty choice on order %s cannot be used: %s"
            .formatted(request.orderId(), selection.error()));
  }
}
