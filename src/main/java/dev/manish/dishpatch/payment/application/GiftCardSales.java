package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.DrawerSession;
import dev.manish.dishpatch.payment.domain.GiftCard;
import dev.manish.dishpatch.payment.domain.GiftCardEntry;
import dev.manish.dishpatch.payment.domain.GiftCardEntryKind;
import dev.manish.dishpatch.payment.domain.GiftCardSettings;
import dev.manish.dishpatch.payment.infrastructure.GiftCardEntryRepository;
import dev.manish.dishpatch.payment.infrastructure.GiftCardRepository;
import dev.manish.dishpatch.payment.infrastructure.GiftCardSettingsRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.idempotency.IdempotentOperation;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequests;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sells gift cards at tills, adds to them and pays them out (KAN-500). None of it is an order, so a
 * sold card never counts as food sales. Cash goes in and out of the till's open drawer, which is
 * locked first, as with any payment; a card is charged on the restaurant's own machine and only
 * noted here.
 */
@Service
public class GiftCardSales {

  /** The most that a card holds. */
  public static final BigDecimal MOST = new BigDecimal("2000.00");

  private final GiftCardRepository cards;
  private final GiftCardEntryRepository entries;
  private final GiftCardSettingsRepository settings;
  private final GiftCardBalances balances;
  private final GiftCardCodes codes;
  private final DrawerSessions drawers;
  private final DrawerCloseOuts closeOuts;
  private final LocationProfiles locations;
  private final RefundProperties limits;
  private final IdempotentRequests idempotentRequests;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param cards saves and finds cards
   * @param entries records what moved their balances
   * @param settings says whether tills sell them
   * @param balances locks cards
   * @param codes makes and reads their codes
   * @param drawers finds the till's drawer
   * @param closeOuts says how much cash is in it
   * @param locations names each location's currency
   * @param limits how much a manager gives back without an owner
   * @param idempotentRequests answers retried requests
   * @param events publishes audit events
   */
  @SuppressWarnings({"checkstyle:ParameterNumber", "java:S107"}) // each is a separate concern
  GiftCardSales(
      GiftCardRepository cards,
      GiftCardEntryRepository entries,
      GiftCardSettingsRepository settings,
      GiftCardBalances balances,
      GiftCardCodes codes,
      DrawerSessions drawers,
      DrawerCloseOuts closeOuts,
      LocationProfiles locations,
      RefundProperties limits,
      IdempotentRequests idempotentRequests,
      ApplicationEventPublisher events) {
    this.cards = cards;
    this.entries = entries;
    this.settings = settings;
    this.balances = balances;
    this.codes = codes;
    this.drawers = drawers;
    this.closeOuts = closeOuts;
    this.locations = locations;
    this.limits = limits;
    this.idempotentRequests = idempotentRequests;
    this.events = events;
  }

  /**
   * Sells a new card. A retry with the same idempotency key gets the first card back.
   *
   * @param locationId where
   * @param ask how much and how the guest pays
   * @param recipient whom it is for, or {@code null}
   * @param staff who sells it, at a till
   * @param idempotencyKey the client's key for this request
   * @return the card and its balance, as first answered
   * @throws DomainException with {@link PaymentErrorCode#GIFT_CARDS_NOT_SOLD}, {@link
   *     PaymentErrorCode#GIFT_CARD_AMOUNT_INVALID} or {@link PaymentErrorCode#DRAWER_NOT_OPEN}
   */
  @Transactional
  public IdempotentResponse<GiftCardChange> sell(
      UUID locationId,
      Ask ask,
      @Nullable String recipient,
      StaffMember staff,
      String idempotencyKey) {
    return once(
        new SaleRequest(locationId, ask, recipient),
        staff,
        idempotencyKey,
        () -> {
          requireSold();
          GiftCard card =
              new GiftCard(locationId, codes.next(), currency(locationId, staff), recipient);
          return putOn(card, GiftCardEntryKind.SOLD, locationId, ask, staff);
        });
  }

  /**
   * Adds to a card that a guest has.
   *
   * @param locationId where
   * @param cardId the card
   * @param ask how much and how the guest pays
   * @param staff who takes it, at a till
   * @param idempotencyKey the client's key for this request
   * @return the card and its balance, as first answered
   * @throws DomainException as {@link #sell}, with {@link PaymentErrorCode#GIFT_CARD_NOT_FOUND} or
   *     with {@link PaymentErrorCode#GIFT_CARD_BLOCKED}
   */
  @Transactional
  public IdempotentResponse<GiftCardChange> add(
      UUID locationId, UUID cardId, Ask ask, StaffMember staff, String idempotencyKey) {
    return once(
        new MoveRequest(locationId, cardId, ask, GiftCardEntryKind.ADDED),
        staff,
        idempotencyKey,
        () -> {
          requireSold();
          GiftCard card = cards.findById(cardId).orElseThrow(balances::notFound);
          requireCurrency(card, currency(locationId, staff));
          return putOn(card, GiftCardEntryKind.ADDED, locationId, ask, staff);
        });
  }

  /**
   * Gives a guest money for what is left on a card, such as the last few dollars or a card that was
   * sold by mistake. Managers do, up to the same limit as for a refund.
   *
   * @param locationId where
   * @param cardId the card
   * @param ask how much, or {@code null} for all that is left, and how
   * @param staff the manager or owner, at a till
   * @param idempotencyKey the client's key for this request
   * @return the card and its balance, as first answered
   * @throws DomainException with {@link PaymentErrorCode#GIFT_CARD_NOT_FOUND}, {@link
   *     PaymentErrorCode#GIFT_CARD_BLOCKED}, {@link PaymentErrorCode#GIFT_CARD_EMPTY}, {@link
   *     PaymentErrorCode#GIFT_CARD_AMOUNT_INVALID}, {@link PaymentErrorCode#REFUND_NEEDS_OWNER},
   *     {@link PaymentErrorCode#DRAWER_NOT_OPEN} or {@link PaymentErrorCode#DRAWER_TOO_LITTLE_CASH}
   */
  @Transactional
  public IdempotentResponse<GiftCardChange> payOut(
      UUID locationId, UUID cardId, Ask ask, StaffMember staff, String idempotencyKey) {
    return once(
        new MoveRequest(locationId, cardId, ask, GiftCardEntryKind.PAID_OUT),
        staff,
        idempotencyKey,
        () -> takeOff(cardId, locationId, ask, staff));
  }

  /**
   * Finds the card that a guest hands over.
   *
   * @param locationId where
   * @param code its code, as staff typed it
   * @param staff who asks
   * @return the card, also when it is blocked or has nothing left
   * @throws DomainException with {@link PaymentErrorCode#GIFT_CARD_NOT_FOUND}
   */
  @Transactional(readOnly = true)
  public GiftCard find(UUID locationId, String code, StaffMember staff) {
    staff.requireWorksAt(locationId);
    return cards.findByCodeHash(GiftCardCodes.hash(code)).orElseThrow(balances::notFound);
  }

  private GiftCardChange putOn(
      GiftCard card, GiftCardEntryKind kind, UUID locationId, Ask ask, StaffMember staff) {
    if (ask.amount() == null) {
      throw invalid("Say how much goes on the card.");
    }
    final DrawerSession drawer = drawer(ask.way(), staff);
    final GiftCard locked = kind == GiftCardEntryKind.SOLD ? card : balances.lock(card.getId());
    Money amount = GiftCardBalances.money(ask.amount(), locked.getBalance());
    if (locked.getBalance().plus(amount).amount().compareTo(MOST) > 0) {
      throw invalid("A gift card holds at most %s.".formatted(MOST.toPlainString()));
    }
    locked.add(amount);
    return record(locked, kind, amount, locationId, ask, drawer, staff);
  }

  private GiftCardChange takeOff(UUID cardId, UUID locationId, Ask ask, StaffMember staff) {
    final DrawerSession drawer = drawer(ask.way(), staff);
    GiftCard card = balances.lock(cardId);
    requireCurrency(card, currency(locationId, staff));
    Money left = card.getBalance();
    if (left.amount().signum() == 0) {
      throw new DomainException(
          PaymentErrorCode.GIFT_CARD_EMPTY, "Nothing is left on this gift card.");
    }
    Money amount = ask.amount() == null ? left : GiftCardBalances.money(ask.amount(), left);
    if (amount.isGreaterThan(left)) {
      throw invalid("Only %s is left on this card.".formatted(left.amount().toPlainString()));
    }
    if (!staff.owner() && amount.amount().compareTo(limits.ownerApprovalAbove()) > 0) {
      throw new DomainException(
          PaymentErrorCode.REFUND_NEEDS_OWNER,
          "Giving back more than %s needs an owner."
              .formatted(limits.ownerApprovalAbove().toPlainString()));
    }
    if (drawer != null && amount.isGreaterThan(closeOuts.report(drawer).expected())) {
      throw new DomainException(
          PaymentErrorCode.DRAWER_TOO_LITTLE_CASH, "The drawer doesn't hold that much cash.");
    }
    card.take(amount);
    return record(card, GiftCardEntryKind.PAID_OUT, amount, locationId, ask, drawer, staff);
  }

  private GiftCardChange record(
      GiftCard card,
      GiftCardEntryKind kind,
      Money amount,
      UUID locationId,
      Ask ask,
      @Nullable DrawerSession drawer,
      StaffMember staff) {
    final GiftCard saved = cards.saveAndFlush(card);
    GiftCardEntry entry =
        entries.saveAndFlush(
            GiftCardEntry.paid(
                saved,
                kind,
                amount,
                GiftCardBalances.where(locationId, staff),
                drawer,
                ask.reference()));
    if (drawer != null) {
      drawers.used(drawer);
    }
    events.publishEvent(
        new AuditEvent(
                "GIFT_CARD_%s".formatted(kind),
                AuditEvent.Outcome.SUCCESS,
                staff.userId(),
                "gift_card",
                saved.getId().toString())
            .withDetail(
                "%s %s %s"
                    .formatted(
                        amount.amount().toPlainString(),
                        amount.currency().getCurrencyCode(),
                        ask.way())));
    return new GiftCardChange(
        entry.getId(),
        saved.getId(),
        saved.getLastFour(),
        amount.amount(),
        saved.getBalance().amount(),
        amount.currency().getCurrencyCode(),
        entry.getCreatedAt());
  }

  private IdempotentResponse<GiftCardChange> once(
      Object body, StaffMember staff, String idempotencyKey, Supplier<GiftCardChange> move) {
    IdempotentRequest request =
        IdempotentRequest.of(
            IdempotentOperation.MOVE_GIFT_CARD, staff.userId().toString(), idempotencyKey, body);
    return idempotentRequests.run(request, HttpStatus.CREATED, GiftCardChange.class, move);
  }

  private @Nullable DrawerSession drawer(Way way, StaffMember staff) {
    return way == Way.CASH ? drawers.lockOpen(staff) : null;
  }

  private void requireSold() {
    if (!settings.find().map(GiftCardSettings::isSoldAtTills).orElse(false)) {
      throw new DomainException(
          PaymentErrorCode.GIFT_CARDS_NOT_SOLD,
          "This restaurant doesn't sell gift cards. An owner can switch them on in the admin.");
    }
  }

  private Currency currency(UUID locationId, StaffMember staff) {
    staff.requireWorksAt(locationId);
    return locations
        .find(locationId)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such location"))
        .currency();
  }

  private static void requireCurrency(GiftCard card, Currency currency) {
    if (!card.getBalance().currency().equals(currency)) {
      throw invalid("This gift card is in another currency.");
    }
  }

  private static DomainException invalid(String why) {
    return new DomainException(PaymentErrorCode.GIFT_CARD_AMOUNT_INVALID, why);
  }

  /** How money for a card changes hands. */
  public enum Way {
    /** Cash, in the till's open drawer. */
    CASH,
    /** A card, on the restaurant's own card machine. */
    CARD
  }

  /**
   * Money for a card.
   *
   * @param amount how much; {@code null} for all that is left when it is paid out
   * @param way how
   * @param reference the card machine's slip, or {@code null}
   */
  public record Ask(@Nullable BigDecimal amount, Way way, @Nullable String reference) {}

  /**
   * What happened to a card. It leaves the code out, because it is kept to answer a retry.
   *
   * @param id the entry
   * @param giftCardId the card
   * @param lastFour the end of its code
   * @param amount how much went on it or came off
   * @param balance what is left on it
   * @param currency the amounts' currency
   * @param at when
   */
  public record GiftCardChange(
      UUID id,
      UUID giftCardId,
      String lastFour,
      BigDecimal amount,
      BigDecimal balance,
      String currency,
      Instant at) {}

  /** What the idempotency key of a sale covers. */
  private record SaleRequest(UUID soldAt, Ask sale, @Nullable String recipient) {}

  /** What the idempotency key of any other move covers. */
  private record MoveRequest(UUID locationId, UUID cardId, Ask ask, GiftCardEntryKind kind) {}
}
