package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.GiftCard;
import dev.manish.dishpatch.payment.domain.GiftCardEntry;
import dev.manish.dishpatch.payment.domain.GiftCardEntryKind;
import dev.manish.dishpatch.payment.domain.GiftCardPurchase;
import dev.manish.dishpatch.payment.domain.GiftCardSettings;
import dev.manish.dishpatch.payment.infrastructure.GiftCardEntryRepository;
import dev.manish.dishpatch.payment.infrastructure.GiftCardPurchaseRepository;
import dev.manish.dishpatch.payment.infrastructure.GiftCardQueries;
import dev.manish.dishpatch.payment.infrastructure.GiftCardQueries.Moved;
import dev.manish.dishpatch.payment.infrastructure.GiftCardQueries.Open;
import dev.manish.dishpatch.payment.infrastructure.GiftCardRepository;
import dev.manish.dishpatch.payment.infrastructure.GiftCardSettingsRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.LikePatterns;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Currency;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What managers and owners do with gift cards in the admin (KAN-500): find one, see what happened
 * to it, block a lost one, give the guest another in its place, and see what cards came to.
 */
@Service
public class GiftCardOffice {

  /** A card moves a handful of times. */
  private static final Limit MOST_ENTRIES = Limit.of(200);

  private final GiftCardRepository cards;
  private final GiftCardEntryRepository entries;
  private final GiftCardPurchaseRepository purchases;
  private final GiftCardSettingsRepository settings;
  private final GiftCardQueries queries;
  private final GiftCardBalances balances;
  private final GiftCardCodes codes;
  private final LocationProfiles locations;
  private final Clock clock;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param cards finds and saves cards
   * @param entries reads and records what moved their balances
   * @param purchases finds how a card was bought on the website
   * @param settings says whether tills and the website sell them
   * @param queries adds up what they moved
   * @param balances names the refusal for an unknown card
   * @param codes makes a new card's code
   * @param locations names each location's zone
   * @param clock the time source
   * @param events publishes audit events
   */
  @SuppressWarnings({"checkstyle:ParameterNumber", "java:S107"}) // each is a separate concern
  GiftCardOffice(
      GiftCardRepository cards,
      GiftCardEntryRepository entries,
      GiftCardPurchaseRepository purchases,
      GiftCardSettingsRepository settings,
      GiftCardQueries queries,
      GiftCardBalances balances,
      GiftCardCodes codes,
      LocationProfiles locations,
      Clock clock,
      ApplicationEventPublisher events) {
    this.cards = cards;
    this.entries = entries;
    this.purchases = purchases;
    this.settings = settings;
    this.queries = queries;
    this.balances = balances;
    this.codes = codes;
    this.locations = locations;
    this.clock = clock;
    this.events = events;
  }

  /**
   * Whether tills sell and take gift cards.
   *
   * @return both; neither until an owner switches it on
   */
  @Transactional(readOnly = true)
  public Offer offer() {
    Optional<GiftCardSettings> latest = settings.find();
    boolean sold = latest.map(GiftCardSettings::isSoldAtTills).orElse(false);
    boolean online = latest.map(GiftCardSettings::isSoldOnline).orElse(false);
    return new Offer(
        sold, online, sold || online || cards.existsByBalanceGreaterThan(BigDecimal.ZERO));
  }

  /**
   * Switches selling gift cards on or off. Cards that are out keep paying either way.
   *
   * @param atTills whether tills sell them, or {@code null} to leave that
   * @param online whether the website sells them, or {@code null} to leave that
   * @param staff the owner
   * @return what holds now
   */
  @Transactional
  public Offer sell(@Nullable Boolean atTills, @Nullable Boolean online, StaffMember staff) {
    GiftCardSettings latest = settings.find().orElseGet(GiftCardSettings::new);
    final boolean tills = atTills == null ? latest.isSoldAtTills() : atTills;
    final boolean website = online == null ? latest.isSoldOnline() : online;
    if (latest.getId() != null
        && latest.isSoldAtTills() == tills
        && latest.isSoldOnline() == website) {
      return offer();
    }
    latest.sellAtTills(tills);
    latest.sellOnline(website);
    UniqueConstraints.save(
        () -> settings.saveAndFlush(latest),
        "uq_gift_card_settings_tenant_id",
        () ->
            new DomainException(
                PlatformErrorCode.STALE_VERSION, "Somebody else just changed this. Look again."));
    events.publishEvent(
        new AuditEvent(
            tills || website ? "GIFT_CARD_SALES_ON" : "GIFT_CARD_SALES_OFF",
            AuditEvent.Outcome.SUCCESS,
            staff.userId(),
            "gift_card_settings",
            null));
    return offer();
  }

  /**
   * Pages the restaurant's cards.
   *
   * @param search the end of a code or a part of whom a card is for, or {@code null} for all
   * @param blocked only blocked cards, only those that pay, or {@code null} for both
   * @param pageable the page and its order
   * @return the cards
   */
  @Transactional(readOnly = true)
  public Page<GiftCard> list(
      @Nullable String search, @Nullable Boolean blocked, Pageable pageable) {
    return cards.search(
        search == null ? null : search.strip().toUpperCase(Locale.ROOT),
        LikePatterns.containing(search),
        blocked,
        pageable);
  }

  /**
   * A card and what happened to it.
   *
   * @param id the card
   * @return both, the newest first
   * @throws DomainException with {@link PaymentErrorCode#GIFT_CARD_NOT_FOUND}
   */
  @Transactional(readOnly = true)
  public Detail read(UUID id) {
    return detail(cards.findById(id).orElseThrow(balances::notFound));
  }

  /**
   * Stops a card that its guest lost, or lets it pay again.
   *
   * @param id the card
   * @param blocked whether it is stopped
   * @param staff the manager or owner
   * @return the card
   * @throws DomainException with {@link PaymentErrorCode#GIFT_CARD_NOT_FOUND}, or {@link
   *     PaymentErrorCode#GIFT_CARD_BLOCKED} when another card took its place
   */
  @Transactional
  public Detail block(UUID id, boolean blocked, StaffMember staff) {
    GiftCard card = cards.findLockedById(id).orElseThrow(balances::notFound);
    if (card.getReplacedBy().isPresent()) {
      throw replaced();
    }
    if (blocked ? card.block(clock.instant()) : card.unblock()) {
      cards.saveAndFlush(card);
      audit(blocked ? "GIFT_CARD_BLOCKED" : "GIFT_CARD_UNBLOCKED", card, staff);
    }
    return detail(card);
  }

  /**
   * Gives a guest a new card with what was left on the one they lost, which is blocked for good.
   *
   * @param id the lost card
   * @param staff the manager or owner
   * @return the new card with its code, which is shown this once
   * @throws DomainException with {@link PaymentErrorCode#GIFT_CARD_NOT_FOUND}, {@link
   *     PaymentErrorCode#GIFT_CARD_EMPTY}, or {@link PaymentErrorCode#GIFT_CARD_BLOCKED} when
   *     another card took its place already
   */
  @Transactional
  public Replacement replace(UUID id, StaffMember staff) {
    GiftCard lost = cards.findLockedById(id).orElseThrow(balances::notFound);
    if (lost.getReplacedBy().isPresent()) {
      throw replaced();
    }
    Money left = lost.getBalance();
    if (left.amount().signum() == 0) {
      throw new DomainException(
          PaymentErrorCode.GIFT_CARD_EMPTY, "Nothing is left on this gift card.");
    }
    final GiftCard card =
        cards.saveAndFlush(
            new GiftCard(
                lost.getLocationId(),
                codes.next(),
                left.currency(),
                lost.getRecipient().orElse(null)));
    lost.block(clock.instant());
    lost.take(left);
    lost.replacedBy(card);
    cards.saveAndFlush(lost);
    card.add(left);
    cards.saveAndFlush(card);
    GiftCardEntry.Where where = GiftCardBalances.where(lost.getLocationId(), staff);
    entries.saveAndFlush(GiftCardEntry.moved(lost, GiftCardEntryKind.MOVED_OUT, left, card, where));
    entries.saveAndFlush(GiftCardEntry.moved(card, GiftCardEntryKind.MOVED_IN, left, lost, where));
    audit("GIFT_CARD_REPLACED", lost, staff);
    return new Replacement(card, codes.read(card));
  }

  /**
   * What gift cards came to at a location.
   *
   * @param locationId the location
   * @param from the first day, in the location's own time zone
   * @param to the last day
   * @param staff the manager or owner
   * @return the sums, and what is open on all the restaurant's cards now
   */
  @Transactional(readOnly = true)
  public Report report(UUID locationId, LocalDate from, LocalDate to, StaffMember staff) {
    staff.requireWorksAt(locationId);
    LocationProfiles.LocationProfile location =
        locations
            .find(locationId)
            .orElseThrow(
                () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such location"));
    if (to.isBefore(from)) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED, "The range ends before it starts.");
    }
    final Instant start = from.atStartOfDay(location.timeZone()).toInstant();
    final Instant end = to.plusDays(1).atStartOfDay(location.timeZone()).toInstant();
    Currency currency = location.currency();
    Map<GiftCardEntryKind, Sum> sums = new EnumMap<>(GiftCardEntryKind.class);
    for (Moved moved : queries.moved(List.of(locationId), start, end)) {
      if (moved.currency().equals(currency.getCurrencyCode())) {
        sums.put(moved.kind(), new Sum(moved.amount(), moved.times()));
      }
    }
    Sum open =
        queries.open().stream()
            .filter(sum -> sum.currency().equals(currency.getCurrencyCode()))
            .findFirst()
            .map(GiftCardOffice::sum)
            .orElse(Sum.NONE);
    return new Report(from, to, currency.getCurrencyCode(), Map.copyOf(sums), open);
  }

  private static Sum sum(Open open) {
    return new Sum(open.amount(), open.times());
  }

  private Detail detail(GiftCard card) {
    return new Detail(
        card,
        entries.findByGiftCardIdOrderByCreatedAtDescIdDesc(card.getId(), MOST_ENTRIES),
        purchases.findByGiftCardId(card.getId()));
  }

  private void audit(String action, GiftCard card, StaffMember staff) {
    events.publishEvent(
        new AuditEvent(
            action,
            AuditEvent.Outcome.SUCCESS,
            staff.operator() ? null : staff.userId(),
            "gift_card",
            card.getId().toString()));
  }

  private static DomainException replaced() {
    return new DomainException(
        PaymentErrorCode.GIFT_CARD_BLOCKED, "Another card took this one's place already.");
  }

  /**
   * What tills do with gift cards.
   *
   * @param sold whether they sell them
   * @param online whether the website sells them
   * @param taken whether guests may pay with them: also while none are sold, as long as something
   *     is left on one
   */
  public record Offer(boolean sold, boolean online, boolean taken) {}

  /**
   * A card and what happened to it.
   *
   * @param card the card
   * @param entries what moved its balance, newest first
   * @param purchase how a guest bought it on the website; empty for one that a till sold
   */
  public record Detail(
      GiftCard card, List<GiftCardEntry> entries, Optional<GiftCardPurchase> purchase) {}

  /**
   * A card that took a lost one's place.
   *
   * @param card the new card
   * @param code its code, in groups of four
   */
  public record Replacement(GiftCard card, String code) {

    /** Leaves the code out, so that no log holds it. */
    @Override
    public String toString() {
      return "Replacement[card=" + card.getId() + "]";
    }
  }

  /**
   * An amount and how often it was made up.
   *
   * @param amount what it comes to, never negative
   * @param times how many times, or on how many cards
   */
  public record Sum(BigDecimal amount, int times) {

    /** Nothing. */
    public static final Sum NONE = new Sum(new BigDecimal("0.00"), 0);
  }

  /**
   * What gift cards came to.
   *
   * @param from the first day
   * @param to the last day
   * @param currency the amounts' currency
   * @param moved what happened at the location
   * @param open what guests can still spend, on all the restaurant's cards, now
   */
  public record Report(
      LocalDate from, LocalDate to, String currency, Map<GiftCardEntryKind, Sum> moved, Sum open) {

    /**
     * What one kind came to.
     *
     * @param kind what happened
     * @return its sum, or nothing
     */
    public Sum of(GiftCardEntryKind kind) {
      return moved.getOrDefault(kind, Sum.NONE);
    }
  }
}
