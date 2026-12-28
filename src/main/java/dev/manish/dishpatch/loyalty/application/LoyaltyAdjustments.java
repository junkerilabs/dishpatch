package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.domain.AdjustmentLimit;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LedgerPosting;
import dev.manish.dishpatch.loyalty.domain.LoyaltyAdjuster;
import dev.manish.dishpatch.loyalty.domain.LoyaltyMember;
import dev.manish.dishpatch.loyalty.domain.PendingAdjustment;
import dev.manish.dishpatch.loyalty.infrastructure.LedgerEntryRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyAdjusterRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyMemberRepository;
import dev.manish.dishpatch.loyalty.infrastructure.PendingAdjustmentRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Manual point adjustments by staff (KAN-127, KAN-261).
 *
 * <p>An adjustment is a ledger row of type {@code ADJUSTMENT} posted through {@link LoyaltyLedger},
 * never an edit of the balance, with a reason the member sees and a note only staff see. Nobody
 * adjusts their own points. Owners may move up to {@link AdjustmentLimit#OWNER} points at once.
 * Managers may move up to {@value AdjustmentLimit#MANAGER_POINTS} points at once and add up to
 * {@value AdjustmentLimit#MANAGER_DAILY_POINTS} points in 24 hours across all members; anything
 * larger is kept as a {@link PendingAdjustment} that an owner approves or declines. A request for
 * an owner, and every {@value AdjustmentLimit#ALERT_EVERY}th adjustment one member of staff makes
 * in 24 hours, raise an alert: an audit row, a warning in the log and the {@value #ALERTS} meter.
 */
@Service
public class LoyaltyAdjustments {

  /** Counts alerts by kind, for an alert rule. */
  static final String ALERTS = "dishpatch.loyalty.adjustment.alerts";

  private static final Logger LOG = LoggerFactory.getLogger(LoyaltyAdjustments.class);

  private static final Duration DAY = Duration.ofHours(24);
  private static final String MEMBER_TARGET = "loyalty_member";
  private static final String STAFF_TARGET = "loyalty_staff";
  private static final String ADJUSTER_UNIQUE = "uq_loyalty_adjusters_tenant_id_staff_id";

  private final LoyaltyLedger ledger;
  private final LedgerEntryRepository entries;
  private final LoyaltyMemberRepository members;
  private final LoyaltyAdjusterRepository adjusters;
  private final PendingAdjustmentRepository pending;
  private final ApplicationEventPublisher events;
  private final MeterRegistry meters;
  private final TransactionTemplate transaction;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param ledger posts adjustments and makes users members
   * @param entries adds up what a member of staff adjusted in the last 24 hours
   * @param members finds the user behind a member
   * @param adjusters locks a member of staff while their day total and adjustment count are read
   * @param pending keeps adjustments that wait for an owner
   * @param events records adjustments, requests, decisions and alerts in the audit log
   * @param meters counts alerts
   * @param transactionManager runs each step of an adjustment or approval
   * @param clock the time
   */
  public LoyaltyAdjustments(
      LoyaltyLedger ledger,
      LedgerEntryRepository entries,
      LoyaltyMemberRepository members,
      LoyaltyAdjusterRepository adjusters,
      PendingAdjustmentRepository pending,
      ApplicationEventPublisher events,
      MeterRegistry meters,
      PlatformTransactionManager transactionManager,
      Clock clock) {
    this.ledger = ledger;
    this.entries = entries;
    this.members = members;
    this.adjusters = adjusters;
    this.pending = pending;
    this.events = events;
    this.meters = meters;
    this.transaction = new TransactionTemplate(transactionManager);
    this.clock = clock;
  }

  /**
   * Adds or removes points by hand: posts them, or keeps them for an owner when they are over a
   * manager's limits.
   *
   * @param userId the user; they become a member if they are not one yet
   * @param adjustment the points and texts
   * @param staffId the member of staff making it
   * @param limit what the staff member's role allows
   * @return the row posted, or the request kept for an owner
   * @throws DomainException {@code LOYALTY_ADJUSTMENT_SELF} for their own points, {@code
   *     LOYALTY_ADJUSTMENT_OVER_LIMIT} when the points are over what even an owner may move, {@code
   *     LOYALTY_INSUFFICIENT_POINTS} when they would take the balance below zero, or {@code
   *     LOYALTY_MEMBER_NOT_FOUND} when the tenant has no such user
   */
  public Outcome adjust(UUID userId, Adjustment adjustment, UUID staffId, AdjustmentLimit limit) {
    if (userId.equals(staffId)) {
      throw self();
    }
    int points = adjustment.points();
    checkSize(points);
    saveAdjusterIfMissing(staffId, () -> checkBalance(ledger.memberFor(userId), points));
    return transaction.execute(status -> adjustLocked(userId, adjustment, staffId, limit));
  }

  /**
   * Adds or removes points when an operator inside the restaurant does it (KAN-355), up to what an
   * owner may move at once. The ledger row names nobody, because an operator is none of the
   * restaurant's users; the audit log names them.
   *
   * @param userId the user; they become a member if they are not one yet
   * @param adjustment the points and texts
   * @return the row posted
   * @throws DomainException as {@link #adjust} does, but for the caller's own points
   */
  @Transactional
  public Adjusted adjustAsOperator(UUID userId, Adjustment adjustment) {
    checkSize(adjustment.points());
    LoyaltyMember member = ledger.memberFor(userId);
    checkBalance(member, adjustment.points());
    return post(member, adjustment.points(), adjustment, null);
  }

  /** Nobody, an owner approving a manager's request included, moves more than an owner may. */
  private static void checkSize(int points) {
    if (!AdjustmentLimit.OWNER.allows(points)) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_ADJUSTMENT_OVER_LIMIT,
          "You can add or remove up to %d points at once."
              .formatted(AdjustmentLimit.OWNER.points()));
    }
  }

  private Outcome adjustLocked(
      UUID userId, Adjustment adjustment, UUID staffId, AdjustmentLimit limit) {
    int points = adjustment.points();
    LoyaltyMember member = ledger.memberFor(userId);
    checkBalance(member, points);
    lockStaff(staffId);
    if (limit == AdjustmentLimit.MANAGER) {
      PendingAdjustment.Why over = managerOver(staffId, points);
      if (over != null) {
        return new Outcome(null, request(member, adjustment, staffId, over));
      }
    }
    Adjusted posted = post(member, adjustment.points(), adjustment, staffId);
    watchVolume(staffId);
    return new Outcome(posted, null);
  }

  /**
   * Adjustments waiting for an owner, oldest first.
   *
   * @param size the most to return
   * @return the requests
   */
  @Transactional(readOnly = true)
  public List<Pending> waiting(int size) {
    return pending
        .findByStatusOrderByCreatedAtAscIdAsc(PendingAdjustment.Status.PENDING, Limit.of(size))
        .stream()
        .map(this::view)
        .toList();
  }

  /**
   * Posts a waiting adjustment.
   *
   * @param id the request
   * @param ownerId the owner approving it
   * @return the request, approved, with the row it posted
   * @throws DomainException {@code LOYALTY_PENDING_ADJUSTMENT_NOT_FOUND}, {@code
   *     LOYALTY_PENDING_ADJUSTMENT_DECIDED}, {@code LOYALTY_ADJUSTMENT_SELF} for the owner's own
   *     points, or {@code LOYALTY_INSUFFICIENT_POINTS} when the balance can no longer cover it
   */
  public Pending approve(UUID id, UUID ownerId) {
    saveAdjusterIfMissing(ownerId, () -> lockWaiting(id));
    return transaction.execute(status -> approveLocked(id, ownerId));
  }

  private Pending approveLocked(UUID id, UUID ownerId) {
    PendingAdjustment request = lockWaiting(id);
    LoyaltyMember member = members.findById(request.getMemberId()).orElseThrow();
    if (member.getUserId().equals(ownerId)) {
      throw self();
    }
    checkBalance(member, request.getPoints());
    lockStaff(ownerId);
    Adjustment adjustment =
        new Adjustment(
            request.getPoints(), request.getReason(), request.getInternalNote().orElse(null));
    Adjusted posted = post(member, request.getPoints(), adjustment, ownerId);
    request.approve(ownerId, posted.id(), clock.instant());
    pending.saveAndFlush(request);
    audit("LOYALTY_ADJUSTMENT_APPROVED", MEMBER_TARGET, member.getId());
    watchVolume(ownerId);
    return view(request);
  }

  /**
   * Refuses a waiting adjustment; nothing is posted.
   *
   * @param id the request
   * @param ownerId the owner declining it
   * @return the request, declined
   * @throws DomainException {@code LOYALTY_PENDING_ADJUSTMENT_NOT_FOUND} or {@code
   *     LOYALTY_PENDING_ADJUSTMENT_DECIDED}
   */
  @Transactional
  public Pending decline(UUID id, UUID ownerId) {
    PendingAdjustment request = lockWaiting(id);
    request.decline(ownerId, clock.instant());
    pending.saveAndFlush(request);
    audit("LOYALTY_ADJUSTMENT_DECLINED", MEMBER_TARGET, request.getMemberId());
    return view(request);
  }

  /**
   * Expires requests nobody decided within {@link PendingAdjustment#EXPIRES_AFTER}, oldest first,
   * which releases what they reserved of their manager's daily total. Each is audited.
   *
   * @param limit the most to expire in this call
   * @return how many expired
   */
  @Transactional
  public int expireStale(int limit) {
    Instant now = clock.instant();
    List<PendingAdjustment> stale =
        pending.findByStatusAndCreatedAtBeforeOrderByCreatedAtAscIdAsc(
            PendingAdjustment.Status.PENDING,
            now.minus(PendingAdjustment.EXPIRES_AFTER),
            Limit.of(limit));
    for (PendingAdjustment request : stale) {
      request.expire(now);
      pending.saveAndFlush(request);
      audit("LOYALTY_ADJUSTMENT_EXPIRED", MEMBER_TARGET, request.getMemberId());
    }
    return stale.size();
  }

  /**
   * Which of a manager's limits an adjustment is over, checked with the restaurant's program locked
   * so two adjustments at once can't both fit under the day total.
   */
  private PendingAdjustment.Why managerOver(UUID staffId, int points) {
    if (!AdjustmentLimit.MANAGER.allows(points)) {
      return PendingAdjustment.Why.OVER_ONE_ADJUSTMENT;
    }
    if (points < 0) {
      return null;
    }
    Instant since = clock.instant().minus(DAY);
    long added = entries.addedBySince(staffId, since) + pending.reservedSince(staffId, since);
    return added + points > AdjustmentLimit.MANAGER_DAILY_POINTS
        ? PendingAdjustment.Why.OVER_DAILY_TOTAL
        : null;
  }

  /**
   * Saves a member of staff's lock row before their first adjustment or approval, in a short
   * transaction of its own that ends before the main one starts, so a request never holds two
   * database connections at once. When two first adjustments race, the loser's insert fails on the
   * unique key and it goes on with the winner's row.
   *
   * @param staffId the member of staff
   * @param firstChecks run before the row is saved, so a request for an unknown member or
   *     adjustment fails with its own error and saves nothing
   */
  private void saveAdjusterIfMissing(UUID staffId, Runnable firstChecks) {
    try {
      transaction.executeWithoutResult(status -> {
        if (adjusters.findByStaffId(staffId).isEmpty()) {
          firstChecks.run();
          adjusters.saveAndFlush(LoyaltyAdjuster.of(staffId));
        }
      });
    } catch (DataIntegrityViolationException e) {
      if (!String.valueOf(e.getMessage()).contains(ADJUSTER_UNIQUE)) {
        throw e;
      }
    }
  }

  /**
   * Locks a member of staff's row until the transaction ends, so their adjustments are checked
   * against the day total and counted for the alert one at a time.
   */
  private void lockStaff(UUID staffId) {
    if (adjusters.findLockedByStaffId(staffId).isEmpty()) {
      throw new IllegalStateException("The staff member's lock row was not saved");
    }
  }

  private Pending request(
      LoyaltyMember member, Adjustment adjustment, UUID staffId, PendingAdjustment.Why why) {
    PendingAdjustment request =
        pending.saveAndFlush(
            PendingAdjustment.request(
                member.getId(),
                adjustment.points(),
                adjustment.reason().strip(),
                blankToNull(adjustment.internalNote()),
                staffId,
                why));
    audit("LOYALTY_ADJUSTMENT_REQUESTED", MEMBER_TARGET, member.getId());
    alert("OWNER_APPROVAL", staffId);
    return view(request);
  }

  private Adjusted post(LoyaltyMember member, int points, Adjustment adjustment, UUID staffId) {
    LedgerEntry entry =
        ledger.post(
            LedgerPosting.of(
                    member.getId(),
                    LedgerEntry.Type.ADJUSTMENT,
                    points,
                    LedgerEntry.Source.ADJUSTMENT,
                    UUID.randomUUID())
                .withReason(adjustment.reason().strip(), blankToNull(adjustment.internalNote()))
                .by(staffId));
    audit("LOYALTY_POINTS_ADJUSTED", MEMBER_TARGET, member.getId());
    return new Adjusted(
        entry.getId(),
        entry.getPoints(),
        entry.getBalanceAfter(),
        entry.getReason().orElse(null),
        entry.getInternalNote().orElse(null),
        entry.getCreatedAt());
  }

  /** Alerts at each {@value AdjustmentLimit#ALERT_EVERY}th adjustment in 24 hours. */
  private void watchVolume(UUID staffId) {
    if (AdjustmentLimit.alertsAt(entries.adjustmentsBySince(staffId, clock.instant().minus(DAY)))) {
      alert("VOLUME", staffId);
    }
  }

  private void alert(String kind, UUID staffId) {
    meters.counter(ALERTS, "kind", kind).increment();
    LOG.atWarn()
        .setMessage("Loyalty adjustment alert")
        .addKeyValue("kind", kind)
        .addKeyValue("staffId", staffId)
        .log();
    audit("LOYALTY_ADJUSTMENT_ALERT", STAFF_TARGET, staffId);
  }

  private PendingAdjustment lockWaiting(UUID id) {
    PendingAdjustment request =
        pending
            .findLockedById(id)
            .orElseThrow(() ->
                new DomainException(
                    LoyaltyErrorCode.LOYALTY_PENDING_ADJUSTMENT_NOT_FOUND,
                    "No adjustment request with that id."));
    if (request.getStatus() != PendingAdjustment.Status.PENDING) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_PENDING_ADJUSTMENT_DECIDED,
          "That request was already %s."
              .formatted(request.getStatus().name().toLowerCase(Locale.ROOT)));
    }
    return request;
  }

  private static void checkBalance(LoyaltyMember member, int points) {
    if (member.getBalance() + (long) points < 0) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_INSUFFICIENT_POINTS,
          "Can't remove %d points; the balance is %d.".formatted(-points, member.getBalance()));
    }
  }

  private static DomainException self() {
    return new DomainException(
        LoyaltyErrorCode.LOYALTY_ADJUSTMENT_SELF,
        "Ask another member of staff to adjust your own points.");
  }

  private Pending view(PendingAdjustment request) {
    UUID userId = members.findById(request.getMemberId()).orElseThrow().getUserId();
    return new Pending(
        request.getId(),
        userId,
        request.getPoints(),
        request.getReason(),
        request.getInternalNote().orElse(null),
        request.getWhy(),
        request.getRequestedBy(),
        request.getCreatedAt(),
        request.getStatus(),
        request.getDecidedBy().orElse(null),
        request.getDecidedAt().orElse(null),
        request.getEntryId().orElse(null));
  }

  private void audit(String action, String targetType, UUID target) {
    events.publishEvent(
        new AuditEvent(action, AuditEvent.Outcome.SUCCESS, null, targetType, target.toString()));
  }

  private static String blankToNull(String text) {
    return text == null || text.isBlank() ? null : text.strip();
  }

  /**
   * A manual adjustment.
   *
   * @param points the signed points, not zero
   * @param reason what the member is told
   * @param internalNote what only staff see, or {@code null}
   */
  public record Adjustment(int points, String reason, String internalNote) {}

  /**
   * The ledger row an adjustment posted.
   *
   * @param id the row
   * @param points the points added or removed
   * @param balanceAfter the balance it left
   * @param reason what the member is told
   * @param internalNote what only staff see, or {@code null}
   * @param createdAt when it was posted
   */
  public record Adjusted(
      UUID id,
      int points,
      int balanceAfter,
      String reason,
      String internalNote,
      Instant createdAt) {}

  /**
   * What an adjustment came to: exactly one of the two is set.
   *
   * @param posted the row posted, or {@code null} when it waits for an owner
   * @param waiting the request kept for an owner, or {@code null} when it was posted
   */
  public record Outcome(Adjusted posted, Pending waiting) {}

  /**
   * An adjustment that waits, or waited, for an owner.
   *
   * @param id the request
   * @param userId the member's user
   * @param points the signed points
   * @param reason what the member will be told
   * @param internalNote what only staff see, or {@code null}
   * @param why which of the manager's limits it is over
   * @param requestedBy the manager
   * @param requestedAt when
   * @param status where it stands
   * @param decidedBy the owner who decided, or {@code null}
   * @param decidedAt when, or {@code null}
   * @param entryId the ledger row an approval posted, or {@code null}
   */
  public record Pending(
      UUID id,
      UUID userId,
      int points,
      String reason,
      String internalNote,
      PendingAdjustment.Why why,
      UUID requestedBy,
      Instant requestedAt,
      PendingAdjustment.Status status,
      UUID decidedBy,
      Instant decidedAt,
      UUID entryId) {}
}
