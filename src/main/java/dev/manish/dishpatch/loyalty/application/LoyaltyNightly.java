package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.application.ProgramReads.Program;
import dev.manish.dishpatch.loyalty.application.ProgramReads.Standing;
import dev.manish.dishpatch.loyalty.domain.Campaign;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LedgerPosting;
import dev.manish.dishpatch.loyalty.domain.LoyaltyMember;
import dev.manish.dishpatch.loyalty.domain.PendingAdjustment;
import dev.manish.dishpatch.loyalty.domain.ProgramTerms;
import dev.manish.dishpatch.loyalty.domain.Tier;
import dev.manish.dishpatch.loyalty.infrastructure.LedgerEntryRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyMemberRepository;
import dev.manish.dishpatch.loyalty.infrastructure.MemberBalances;
import dev.manish.dishpatch.loyalty.infrastructure.MemberTiers;
import dev.manish.dishpatch.loyalty.infrastructure.NightlyMembers;
import dev.manish.dishpatch.loyalty.infrastructure.NightlyMembers.EndedOverride;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The nightly loyalty run for one tenant (KAN-132). It runs these steps in order:
 *
 * <ol>
 *   <li>expires whole balances with no activity in the expiry period;
 *   <li>works out every member's tier again, then clears tier overrides that have ended and records
 *       the change back to the tier the points reach;
 *   <li>pays each live birthday campaign's bonus to the members whose birthday is today (UTC);
 *   <li>expires manager adjustments that waited for an owner longer than {@link
 *       PendingAdjustment#EXPIRES_AFTER} (KAN-261);
 *   <li>checks that every cached balance matches the ledger.
 * </ol>
 *
 * <p>The first three run only while the program is on. Each member is changed in a transaction of
 * its own, so one failure does not undo the others; the run goes on, counts the failures, and then
 * fails so the task is retried. A run is safe to repeat: an expiry is keyed by member and day, and
 * a birthday bonus by campaign, member and year, so the ledger takes each once.
 */
@Service
public class LoyaltyNightly {

  /** Members read per batch. */
  static final int BATCH = 500;

  /** The most balance mismatches reported per run. */
  static final int MISMATCH_LIMIT = 100;

  /** How long a birthday must have been set before it pays, so setting it to today pays nothing. */
  static final Duration BIRTHDAY_SETTLE = Duration.ofDays(1);

  /** The note on the tier change recorded when an override ends, as legacy wrote it. */
  static final String OVERRIDE_ENDED = "Override ended";

  private static final Logger LOG = LoggerFactory.getLogger(LoyaltyNightly.class);

  private final ProgramReads reads;
  private final LoyaltyLedger ledger;
  private final TierRefresh tiers;
  private final NightlyMembers nightly;
  private final MemberTiers memberTiers;
  private final LoyaltyMemberRepository members;
  private final LedgerEntryRepository entries;
  private final LoyaltyAdjustments adjustments;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param reads loads the program, its campaigns and a member's standing
   * @param ledger posts expiries and bonuses and checks balances
   * @param tiers works out every member's tier again
   * @param nightly finds the members each step works on
   * @param memberTiers records tier changes
   * @param members finds a member's user
   * @param entries finds a bonus already paid
   * @param adjustments expires manager adjustments that waited too long
   * @param transactions runs each member's change in its own transaction
   * @param clock the time of the run
   */
  public LoyaltyNightly(
      ProgramReads reads,
      LoyaltyLedger ledger,
      TierRefresh tiers,
      NightlyMembers nightly,
      MemberTiers memberTiers,
      LoyaltyMemberRepository members,
      LedgerEntryRepository entries,
      LoyaltyAdjustments adjustments,
      TransactionTemplate transactions,
      Clock clock) {
    this.reads = reads;
    this.ledger = ledger;
    this.tiers = tiers;
    this.nightly = nightly;
    this.memberTiers = memberTiers;
    this.members = members;
    this.entries = entries;
    this.adjustments = adjustments;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * Runs the nightly work for the current tenant.
   *
   * @param day the day the run is for, in UTC; it keys the expiries and picks the birthdays
   * @return what changed
   * @throws IllegalStateException when some members could not be changed, after the others were, so
   *     the task is retried
   */
  public Summary run(LocalDate day) {
    Instant now = clock.instant();
    Program program = Objects.requireNonNull(transactions.execute(status -> reads.program()));
    Counter failures = new Counter();
    int expired = 0;
    int tierChanges = 0;
    int overridesEnded = 0;
    int birthdayBonuses = 0;
    if (program.settings().isEnabled()) {
      expired = expire(program.terms(), day, now, failures);
      tierChanges = tiers.refreshAll();
      overridesEnded = endOverrides(now, failures);
      birthdayBonuses = payBirthdays(day, now, failures);
    }
    int adjustmentsExpired = expireAdjustments();
    List<MemberBalances.Mismatch> mismatches = ledger.balanceMismatches(MISMATCH_LIMIT);
    if (!mismatches.isEmpty()) {
      LOG.atError()
          .setMessage("Loyalty balances differ from the ledger")
          .addKeyValue("items", mismatches.size())
          .addKeyValue(
              "memberIds", mismatches.stream().map(MemberBalances.Mismatch::memberId).toList())
          .log();
    }
    Summary summary =
        new Summary(
            expired,
            tierChanges,
            overridesEnded,
            birthdayBonuses,
            mismatches.size(),
            failures.count,
            adjustmentsExpired);
    LOG.atInfo()
        .setMessage("Loyalty nightly run finished")
        .addKeyValue("expired", expired)
        .addKeyValue("tierChanges", tierChanges)
        .addKeyValue("overridesEnded", overridesEnded)
        .addKeyValue("birthdayBonuses", birthdayBonuses)
        .addKeyValue("balanceMismatches", mismatches.size())
        .addKeyValue("failed", failures.count)
        .addKeyValue("adjustmentsExpired", adjustmentsExpired)
        .log();
    if (failures.count > 0) {
      throw new IllegalStateException(
          "%d loyalty members could not be changed; the run will be retried"
              .formatted(failures.count));
    }
    return summary;
  }

  /** Expires waiting manager adjustments in batches, each batch in a transaction of its own. */
  private int expireAdjustments() {
    int total = 0;
    int expired;
    do {
      expired = adjustments.expireStale(BATCH);
      total += expired;
    } while (expired == BATCH);
    return total;
  }

  /** Expires the whole balance of each member with no activity in the expiry period. */
  private int expire(ProgramTerms terms, LocalDate day, Instant now, Counter failures) {
    if (!terms.expiryEnabled()) {
      return 0;
    }
    int months = terms.expiryMonths();
    String reason = "Points expired after %d months without activity".formatted(months);
    Counter expired = new Counter();
    forEachBatch(
        after -> nightly.expiring(after, now, months, BATCH),
        memberId ->
            expired.count +=
                inOwnTransaction(
                    memberId,
                    failures,
                    () -> {
                      OptionalInt balance = nightly.lockExpiring(memberId, now, months);
                      if (balance.isEmpty()) {
                        return 0;
                      }
                      ledger.post(
                          LedgerPosting.of(
                                  memberId,
                                  LedgerEntry.Type.EXPIRY,
                                  -balance.getAsInt(),
                                  LedgerEntry.Source.JOB,
                                  memberId)
                              .withKey(day.toString())
                              .withReason(reason, null));
                      return 1;
                    }));
    return expired.count;
  }

  /**
   * Clears tier overrides that have ended, after the refresh has set the tier the points reach, and
   * records the change from the override to that tier.
   */
  private int endOverrides(Instant now, Counter failures) {
    Counter ended = new Counter();
    forEachBatch(
        after -> nightly.endedOverrides(after, now, BATCH),
        memberId ->
            ended.count +=
                inOwnTransaction(
                    memberId,
                    failures,
                    () -> {
                      Optional<EndedOverride> row = nightly.lockEndedOverride(memberId, now);
                      if (row.isEmpty() || !nightly.clearEndedOverride(memberId, now)) {
                        return 0;
                      }
                      if (!Objects.equals(row.get().overrideId(), row.get().tierId())) {
                        memberTiers.recordChange(
                            memberId,
                            row.get().overrideId(),
                            row.get().tierId(),
                            "OVERRIDE_CLEARED",
                            OVERRIDE_ENDED,
                            null);
                      }
                      return 1;
                    }));
    return ended.count;
  }

  /** Pays each live birthday campaign's bonus to the members whose birthday is today. */
  private int payBirthdays(LocalDate day, Instant now, Counter failures) {
    Program program = Objects.requireNonNull(transactions.execute(status -> reads.program()));
    List<Campaign> birthday =
        Objects.requireNonNull(
            transactions.execute(status ->
                reads.campaigns(program).stream()
                    .filter(campaign -> campaign.type() == Campaign.Type.BIRTHDAY)
                    .toList()));
    if (birthday.isEmpty()) {
      return 0;
    }
    Instant setBefore = now.minus(BIRTHDAY_SETTLE);
    Counter paid = new Counter();
    forEachBatch(
        after -> nightly.birthdays(after, day, setBefore, BATCH),
        memberId ->
            paid.count +=
                inOwnTransaction(
                    memberId,
                    failures,
                    () -> {
                      Optional<UUID> userId =
                          members.findById(memberId).map(LoyaltyMember::getUserId);
                      if (userId.isEmpty()) {
                        return 0;
                      }
                      Standing standing = reads.standing(program, userId.get());
                      int bonuses = 0;
                      for (Campaign campaign : birthday) {
                        if (!Tier.meets(
                            campaign.minTier(),
                            Optional.ofNullable(standing.tier()),
                            program.terms().tiersEnabled())) {
                          continue;
                        }
                        LedgerPosting posting =
                            LedgerPosting.of(
                                    memberId,
                                    LedgerEntry.Type.BIRTHDAY_BONUS,
                                    campaign.bonusPoints(),
                                    LedgerEntry.Source.JOB,
                                    memberId)
                                .withKey("%s:%d".formatted(campaign.id(), day.getYear()))
                                .withCampaign(campaign.id())
                                .withReason("Happy birthday: %s".formatted(campaign.name()), null);
                        if (entries.findByKey(posting.key()).isEmpty()) {
                          ledger.post(posting);
                          bonuses++;
                        }
                      }
                      if (bonuses > 0) {
                        tiers.refreshMember(memberId);
                      }
                      return bonuses;
                    }));
    return paid.count;
  }

  /** Reads members in batches by id and works on each. */
  private void forEachBatch(Function<UUID, List<UUID>> page, Consumer<UUID> work) {
    UUID after = null;
    while (true) {
      UUID start = after;
      List<UUID> ids = Objects.requireNonNull(transactions.execute(status -> page.apply(start)));
      ids.forEach(work);
      if (ids.size() < BATCH) {
        return;
      }
      after = ids.getLast();
    }
  }

  /**
   * Changes one member in a transaction of its own; a failure is logged and counted.
   *
   * @return how many changes the transaction committed, or 0 when it failed and rolled back
   */
  private int inOwnTransaction(UUID memberId, Counter failures, IntSupplier change) {
    try {
      return Objects.requireNonNull(transactions.execute(status -> change.getAsInt()));
    } catch (RuntimeException error) {
      failures.count++;
      LOG.atWarn()
          .setMessage("Loyalty nightly change failed for one member; continuing")
          .addKeyValue("memberId", memberId)
          .setCause(error)
          .log();
      return 0;
    }
  }

  /** A count a lambda can raise. */
  private static final class Counter {
    private int count;
  }

  /**
   * What one run changed.
   *
   * @param expired balances that expired
   * @param tierChanges members whose tier in force changed in the refresh
   * @param overridesEnded tier overrides cleared because they ended
   * @param birthdayBonuses birthday bonuses paid
   * @param balanceMismatches members whose cached balance differs from the ledger, up to {@value
   *     #MISMATCH_LIMIT}
   * @param failed members that could not be changed
   * @param adjustmentsExpired manager adjustments that waited too long for an owner
   */
  public record Summary(
      int expired,
      int tierChanges,
      int overridesEnded,
      int birthdayBonuses,
      int balanceMismatches,
      int failed,
      int adjustmentsExpired) {}
}
