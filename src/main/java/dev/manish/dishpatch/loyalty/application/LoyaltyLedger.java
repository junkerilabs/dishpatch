package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LedgerPosting;
import dev.manish.dishpatch.loyalty.domain.LoyaltyMember;
import dev.manish.dishpatch.loyalty.infrastructure.LedgerEntryRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyMemberRepository;
import dev.manish.dishpatch.loyalty.infrastructure.MemberBalances;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The only way points move: posts a {@link LedgerPosting} as one ledger row and the matching change
 * to the member's cached balance, in one transaction (ADR 0018).
 *
 * <p>A posting first locks the member's row, so postings for one member run one at a time. It then
 * looks for a row with the same unique key and, if there is one, returns it without moving the
 * balance: retries and repeated hooks are safe. Otherwise one conditional update moves the balance
 * only if it stays at zero or more, and the row is added with the balance it left. The unique key
 * in the database stays as the last guard.
 *
 * <p>Callers join their own transaction, such as an order's, so the points and the order commit or
 * roll back together.
 */
@Service
public class LoyaltyLedger {

  private final LoyaltyMemberRepository members;
  private final LedgerEntryRepository entries;
  private final MemberBalances balances;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param members reads members
   * @param entries adds and finds ledger rows
   * @param balances creates members and moves their balances
   * @param clock the time activity is recorded at
   */
  public LoyaltyLedger(
      LoyaltyMemberRepository members,
      LedgerEntryRepository entries,
      MemberBalances balances,
      Clock clock) {
    this.members = members;
    this.entries = entries;
    this.balances = balances;
    this.clock = clock;
  }

  /**
   * The member a user is, made a member now if they are not one yet (membership is automatic on the
   * first earn or redemption).
   *
   * @param userId the signed-in user
   * @return the member
   * @throws DomainException with {@link LoyaltyErrorCode#LOYALTY_MEMBER_NOT_FOUND} if the current
   *     tenant has no such user
   */
  @Transactional
  public LoyaltyMember memberFor(UUID userId) {
    return balances
        .memberFor(userId)
        .flatMap(members::findById)
        .orElseThrow(() -> notFound("No user %s to make a member of.".formatted(userId)));
  }

  /**
   * Posts points to a member's ledger, once per unique key.
   *
   * @param posting what to post
   * @return the new row, or the row posted earlier with the same key, whose points and links are
   *     the earlier posting's
   * @throws DomainException with {@link LoyaltyErrorCode#LOYALTY_MEMBER_NOT_FOUND} if the current
   *     tenant has no such member, or {@link LoyaltyErrorCode#LOYALTY_INSUFFICIENT_POINTS} if the
   *     points would take the balance below zero
   */
  @Transactional
  public LedgerEntry post(LedgerPosting posting) {
    if (!balances.lock(posting.memberId())) {
      throw notFound("No loyalty member %s.".formatted(posting.memberId()));
    }
    Optional<LedgerEntry> earlier = entries.findByKey(posting.key());
    if (earlier.isPresent()) {
      return earlier.get();
    }
    LedgerEntry.Type type = posting.type();
    int balanceAfter =
        balances
            .add(
                posting.memberId(),
                posting.points(),
                type.movesLifetime() ? posting.points() : 0,
                type.isActivity(),
                clock.instant())
            .orElseThrow(() ->
                new DomainException(
                    LoyaltyErrorCode.LOYALTY_INSUFFICIENT_POINTS,
                    "The balance is too small to take %d points.".formatted(-posting.points())));
    return entries.saveAndFlush(LedgerEntry.record(posting, balanceAfter));
  }

  /**
   * The members whose cached balance differs from the sum of their ledger rows, which should never
   * happen; the nightly check reports them.
   *
   * @param limit the most to return
   * @return the members, by id
   */
  @Transactional(readOnly = true)
  public List<MemberBalances.Mismatch> balanceMismatches(int limit) {
    return balances.mismatches(limit);
  }

  private static DomainException notFound(String detail) {
    return new DomainException(LoyaltyErrorCode.LOYALTY_MEMBER_NOT_FOUND, detail);
  }
}
