package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LedgerLine;
import dev.manish.dishpatch.loyalty.infrastructure.LedgerReports;
import dev.manish.dishpatch.loyalty.infrastructure.LedgerReports.LedgerSearch;
import dev.manish.dishpatch.loyalty.infrastructure.MemberDirectory;
import dev.manish.dishpatch.loyalty.infrastructure.MemberDirectory.MemberIdentity;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The points ledger for staff (KAN-127, KAN-128): every member's rows or one member's, with the
 * staff notes and who made each change, newest first, filtered by local days, type, campaign,
 * reward and the member's name or email. Owners and managers read every location's rows: the
 * program, and so the ledger, covers every location.
 */
@Service
public class LoyaltyLedgerReports {

  private final LedgerReports reports;
  private final MemberDirectory directory;

  /**
   * Creates the service.
   *
   * @param reports reads ledger rows
   * @param directory finds the member a user is
   */
  public LoyaltyLedgerReports(LedgerReports reports, MemberDirectory directory) {
    this.reports = reports;
    this.directory = directory;
  }

  /**
   * One page of every member's ledger rows, newest first.
   *
   * @param filter the filters; a user who is not a member has no rows
   * @param after the last row of the previous page, or {@code null} for the first page
   * @param size the most rows on the page
   * @return the page
   * @throws DomainException {@code LOYALTY_INVALID_PERIOD} when the dates or time zone are not
   *     valid
   */
  @Transactional(readOnly = true)
  public LedgerPage transactions(LedgerFilter filter, LedgerPosition after, int size) {
    Optional<UUID> memberId = Optional.empty();
    if (filter.userId() != null) {
      memberId = directory.findByUserId(filter.userId()).map(MemberIdentity::memberId);
      if (memberId.isEmpty()) {
        return new LedgerPage(List.of(), null);
      }
    }
    return page(search(filter, memberId.orElse(null)), after, size);
  }

  /**
   * One page of a member's ledger rows, newest first.
   *
   * @param userId the user who is the member
   * @param filter the other filters; its user is ignored
   * @param after the last row of the previous page, or {@code null} for the first page
   * @param size the most rows on the page
   * @return the page
   * @throws DomainException {@code LOYALTY_MEMBER_NOT_FOUND} when the user is not a member, or
   *     {@code LOYALTY_INVALID_PERIOD} when the dates or time zone are not valid
   */
  @Transactional(readOnly = true)
  public LedgerPage memberTransactions(
      UUID userId, LedgerFilter filter, LedgerPosition after, int size) {
    UUID memberId =
        directory
            .findByUserId(userId)
            .map(MemberIdentity::memberId)
            .orElseThrow(() ->
                new DomainException(
                    LoyaltyErrorCode.LOYALTY_MEMBER_NOT_FOUND,
                    "User %s is not a loyalty member.".formatted(userId)));
    return page(search(filter, memberId), after, size);
  }

  private LedgerPage page(LedgerSearch search, LedgerPosition after, int size) {
    List<LedgerLine> rows =
        reports.entries(
            search,
            after == null ? null : after.createdAt(),
            after == null ? null : after.id(),
            size + 1);
    if (rows.size() <= size) {
      return new LedgerPage(rows, null);
    }
    List<LedgerLine> page = rows.subList(0, size);
    LedgerLine last = page.getLast();
    return new LedgerPage(page, new LedgerPosition(last.createdAt(), last.id()));
  }

  /** The search for a filter, with the member it names already found. */
  static LedgerSearch search(LedgerFilter filter, UUID memberId) {
    DayRange days = DayRange.of(filter.from(), filter.to(), filter.timeZone());
    return new LedgerSearch(
        memberId,
        filter.types(),
        days.from(),
        days.to(),
        filter.campaignId(),
        filter.rewardId(),
        pattern(filter.search()));
  }

  /** A name or email search as a {@code LIKE} pattern, or {@code null} for no search. */
  static String pattern(String search) {
    return search == null || search.isBlank() ? null : CatalogReferences.containing(search);
  }

  /**
   * What ledger rows to list.
   *
   * @param userId only this user's rows, or {@code null} for every member
   * @param types only rows of these types; empty for every type
   * @param from the first local day, or {@code null}
   * @param to the last local day, inclusive, or {@code null}
   * @param timeZone the IANA time zone the days are counted in
   * @param campaignId only rows naming this campaign, or {@code null}
   * @param rewardId only rows naming this reward, or {@code null}
   * @param search part of the member's name or email, or {@code null}
   */
  public record LedgerFilter(
      UUID userId,
      Set<LedgerEntry.Type> types,
      LocalDate from,
      LocalDate to,
      String timeZone,
      UUID campaignId,
      UUID rewardId,
      String search) {

    /** Copies the types. */
    public LedgerFilter {
      types = types == null ? Set.of() : Set.copyOf(types);
    }
  }

  /**
   * One page of ledger rows.
   *
   * @param transactions the rows, newest first
   * @param next where the page ended, or {@code null} on the last page
   */
  public record LedgerPage(List<LedgerLine> transactions, LedgerPosition next) {

    /** Copies the rows. */
    public LedgerPage {
      transactions = List.copyOf(transactions);
    }
  }
}
