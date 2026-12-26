package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LedgerLine;
import dev.manish.dishpatch.loyalty.domain.Redemption;
import dev.manish.dishpatch.loyalty.infrastructure.LedgerReports;
import dev.manish.dishpatch.loyalty.infrastructure.LedgerReports.LedgerSearch;
import dev.manish.dishpatch.loyalty.infrastructure.LedgerReports.RedemptionSearch;
import dev.manish.dishpatch.loyalty.infrastructure.MemberDirectory;
import dev.manish.dishpatch.loyalty.infrastructure.MemberDirectory.MemberIdentity;
import dev.manish.dishpatch.loyalty.infrastructure.MemberText;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.ReportTransaction;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The points ledger for staff (KAN-127, KAN-128): every member's rows or one member's, with the
 * staff notes and who made each change, and the redemptions among them, newest first, filtered by
 * local days, type, campaign, reward and the member's name or email, as pages or as exports of at
 * most {@value #EXPORT_ROWS} rows. Owners and managers read every location's rows: the program, and
 * so the ledger, covers every location. Every export is audited.
 */
@Service
public class LoyaltyLedgerReports {

  /** The most rows an export holds, as legacy allowed. */
  public static final int EXPORT_ROWS = 50_000;

  private final LedgerReports reports;
  private final MemberDirectory directory;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param reports reads ledger rows
   * @param directory finds the member a user is
   * @param events records exports in the audit log
   */
  public LoyaltyLedgerReports(
      LedgerReports reports, MemberDirectory directory, ApplicationEventPublisher events) {
    this.reports = reports;
    this.directory = directory;
    this.events = events;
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
    LedgerSearch search = search(filter);
    Members members = members(filter.userId());
    return members.none()
        ? new LedgerPage(List.of(), null)
        : page(search.withMember(members.memberId()), after, size);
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
    return page(search(filter).withMember(memberId), after, size);
  }

  /**
   * Checks an export of ledger rows and records it in the audit log, before any row is written.
   *
   * @param filter the filters
   * @throws DomainException {@code LOYALTY_INVALID_PERIOD} when the dates or time zone are not
   *     valid
   */
  @Transactional
  public void beginTransactionExport(LedgerFilter filter) {
    search(filter);
    audit(Export.TRANSACTIONS);
  }

  /**
   * Hands the ledger rows of an export to a consumer, newest first, at most {@value #EXPORT_ROWS}.
   *
   * @param filter the filters; a user who is not a member has no rows
   * @param rows takes each row
   */
  @ReportTransaction
  public void eachTransaction(LedgerFilter filter, Consumer<LedgerLine> rows) {
    LedgerSearch search = search(filter);
    Members members = members(filter.userId());
    if (!members.none()) {
      reports.eachEntry(search.withMember(members.memberId()), EXPORT_ROWS, rows);
    }
  }

  /**
   * One page of redemptions, newest first.
   *
   * @param filter the filters; a user who is not a member has none
   * @param after the last redemption of the previous page, or {@code null} for the first page
   * @param size the most redemptions on the page
   * @return the page
   * @throws DomainException {@code LOYALTY_INVALID_PERIOD} when the dates or time zone are not
   *     valid
   */
  @Transactional(readOnly = true)
  public RedemptionPage redemptions(RedemptionFilter filter, LedgerPosition after, int size) {
    RedemptionSearch search = search(filter);
    Members members = members(filter.userId());
    if (members.none()) {
      return new RedemptionPage(List.of(), null);
    }
    List<Redemption> rows =
        reports.redemptions(
            search.withMember(members.memberId()),
            after == null ? null : after.createdAt(),
            after == null ? null : after.id(),
            size + 1);
    if (rows.size() <= size) {
      return new RedemptionPage(rows, null);
    }
    List<Redemption> page = rows.subList(0, size);
    Redemption last = page.getLast();
    return new RedemptionPage(page, new LedgerPosition(last.createdAt(), last.id()));
  }

  /**
   * Checks an export of redemptions and records it in the audit log, before any row is written.
   *
   * @param filter the filters
   * @throws DomainException {@code LOYALTY_INVALID_PERIOD} when the dates or time zone are not
   *     valid
   */
  @Transactional
  public void beginRedemptionExport(RedemptionFilter filter) {
    search(filter);
    audit(Export.REDEMPTIONS);
  }

  /**
   * Hands the redemptions of an export to a consumer, newest first, at most {@value #EXPORT_ROWS}.
   *
   * @param filter the filters; a user who is not a member has none
   * @param rows takes each redemption
   */
  @ReportTransaction
  public void eachRedemption(RedemptionFilter filter, Consumer<Redemption> rows) {
    RedemptionSearch search = search(filter);
    Members members = members(filter.userId());
    if (!members.none()) {
      reports.eachRedemption(search.withMember(members.memberId()), EXPORT_ROWS, rows);
    }
  }

  /**
   * Records an export in the audit log.
   *
   * @param export what was exported
   */
  @Transactional
  public void audit(Export export) {
    events.publishEvent(
        new AuditEvent(export.action, AuditEvent.Outcome.SUCCESS, null, null, null));
  }

  /** The members a filter's user names: every member, one member, or none. */
  private Members members(UUID userId) {
    if (userId == null) {
      return Members.EVERY;
    }
    return directory
        .findByUserId(userId)
        .map(member -> new Members(member.memberId(), false))
        .orElse(Members.NONE);
  }

  /**
   * The members a filter names.
   *
   * @param memberId the one member, or {@code null} for every member or none
   * @param none whether the user named is not a member, so nothing matches
   */
  private record Members(UUID memberId, boolean none) {

    static final Members EVERY = new Members(null, false);
    static final Members NONE = new Members(null, true);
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

  /** The search for a filter, for every member until one is named. */
  static LedgerSearch search(LedgerFilter filter) {
    DayRange days = DayRange.of(filter.from(), filter.to(), filter.timeZone());
    return new LedgerSearch(
        null,
        filter.types(),
        days.from(),
        days.to(),
        filter.campaignId(),
        filter.rewardId(),
        memberText(filter.search()));
  }

  /** The search for a redemption filter, for every member until one is named. */
  static RedemptionSearch search(RedemptionFilter filter) {
    DayRange days = DayRange.of(filter.from(), filter.to(), filter.timeZone());
    return new RedemptionSearch(
        null,
        days.from(),
        days.to(),
        filter.kind(),
        filter.rewardId(),
        memberText(filter.search()),
        filter.includeReversed());
  }

  /** Who a search for part of a name or a whole email looks for, or {@code null} for no search. */
  static MemberText memberText(String search) {
    return search == null || search.isBlank()
        ? null
        : new MemberText(
            CatalogReferences.containing(search), search.strip().toLowerCase(Locale.ROOT));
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
   * @param search part of the member's name, or their whole email, or {@code null}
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

  /** What an export holds, with the action it is audited as. */
  public enum Export {
    /** The member list. */
    MEMBERS("LOYALTY_MEMBERS_EXPORTED"),
    /** The ledger rows. */
    TRANSACTIONS("LOYALTY_TRANSACTIONS_EXPORTED"),
    /** The redemptions. */
    REDEMPTIONS("LOYALTY_REDEMPTIONS_EXPORTED");

    private final String action;

    /** Binds each export to its audit action. */
    Export(String action) {
      this.action = action;
    }
  }

  /**
   * What redemptions to list.
   *
   * @param userId only this user's redemptions, or {@code null} for every member
   * @param from the first local day, or {@code null}
   * @param to the last local day, inclusive, or {@code null}
   * @param timeZone the IANA time zone the days are counted in
   * @param kind only rewards or only pay with points, or {@code null} for both
   * @param rewardId only redemptions of this reward, or {@code null}
   * @param search part of the member's name, or their whole email, or {@code null}
   * @param includeReversed whether to include redemptions given back
   */
  public record RedemptionFilter(
      UUID userId,
      LocalDate from,
      LocalDate to,
      String timeZone,
      Redemption.Kind kind,
      UUID rewardId,
      String search,
      boolean includeReversed) {}

  /**
   * One page of redemptions.
   *
   * @param redemptions the redemptions, newest first
   * @param next where the page ended, or {@code null} on the last page
   */
  public record RedemptionPage(List<Redemption> redemptions, LedgerPosition next) {

    /** Copies the redemptions. */
    public RedemptionPage {
      redemptions = List.copyOf(redemptions);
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
