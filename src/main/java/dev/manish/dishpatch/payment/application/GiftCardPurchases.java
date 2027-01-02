package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.location.CardPayments;
import dev.manish.dishpatch.location.CardPayments.CardSetup;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.payment.GiftCardBought;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.DisputeStatus;
import dev.manish.dishpatch.payment.domain.GiftCard;
import dev.manish.dishpatch.payment.domain.GiftCardEntry;
import dev.manish.dishpatch.payment.domain.GiftCardEntryKind;
import dev.manish.dishpatch.payment.domain.GiftCardPurchase;
import dev.manish.dishpatch.payment.domain.GiftCardPurchase.Buyer;
import dev.manish.dishpatch.payment.domain.GiftCardPurchase.Gift;
import dev.manish.dishpatch.payment.domain.GiftCardSettings;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.PaymentVerification;
import dev.manish.dishpatch.payment.domain.ReportedDispute;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.infrastructure.GiftCardEntryRepository;
import dev.manish.dishpatch.payment.infrastructure.GiftCardPurchaseRepository;
import dev.manish.dishpatch.payment.infrastructure.GiftCardRepository;
import dev.manish.dishpatch.payment.infrastructure.GiftCardSettingsRepository;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.Intent;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.idempotency.IdempotencyErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.Currency;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Gift cards that guests buy on the website (KAN-500). The guest pays the location's own payment
 * account. The card is made once Stripe says that the money arrived, by its webhook or when the
 * page asks, whichever comes first, and its code goes out by email.
 *
 * <p>Stripe is called outside any database transaction, as for an order's payment.
 */
@Service
public class GiftCardPurchases {

  /** The least that the website sells a card for: a payment costs the restaurant some of it. */
  public static final BigDecimal LEAST = new BigDecimal("5.00");

  /** The most, below what a till may sell: nobody sees who pays here. */
  public static final BigDecimal MOST = new BigDecimal("500.00");

  /** The bank left the money with the restaurant, so the card keeps paying. */
  private static final Set<DisputeStatus> SETTLED_FOR_US =
      Set.of(DisputeStatus.WON, DisputeStatus.WARNING_CLOSED, DisputeStatus.PREVENTED);

  private static final Logger LOG = LoggerFactory.getLogger(GiftCardPurchases.class);

  private final GiftCardPurchaseRepository purchases;
  private final GiftCardRepository cards;
  private final GiftCardEntryRepository entries;
  private final GiftCardSettingsRepository settings;
  private final GiftCardCodes codes;
  private final StripePaymentIntents stripe;
  private final CardPayments cardPayments;
  private final LocationProfiles locations;
  private final Clock clock;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate transactions;

  /**
   * Creates the service.
   *
   * @param purchases finds and saves purchases
   * @param cards saves the cards they make
   * @param entries records what goes on them
   * @param settings says whether the website sells them
   * @param codes makes each card's code
   * @param stripe takes the payments
   * @param cardPayments says whether a location takes cards online
   * @param locations names each location's currency
   * @param clock the time source
   * @param events publishes audit events, and the sale for its emails
   * @param transactionManager writes before and after Stripe is called
   */
  @SuppressWarnings({"checkstyle:ParameterNumber", "java:S107"}) // each is a separate concern
  GiftCardPurchases(
      GiftCardPurchaseRepository purchases,
      GiftCardRepository cards,
      GiftCardEntryRepository entries,
      GiftCardSettingsRepository settings,
      GiftCardCodes codes,
      StripePaymentIntents stripe,
      CardPayments cardPayments,
      LocationProfiles locations,
      Clock clock,
      ApplicationEventPublisher events,
      PlatformTransactionManager transactionManager) {
    this.purchases = purchases;
    this.cards = cards;
    this.entries = entries;
    this.settings = settings;
    this.codes = codes;
    this.stripe = stripe;
    this.cardPayments = cardPayments;
    this.locations = locations;
    this.clock = clock;
    this.events = events;
    this.transactions = new TransactionTemplate(transactionManager);
  }

  /**
   * What a location's website sells.
   *
   * @param locationId the location
   * @return the offer, or empty when it sells no cards or can't take a payment now
   */
  @Transactional(readOnly = true)
  public Optional<Offer> offer(UUID locationId) {
    return offerNow(locationId);
  }

  private Optional<Offer> offerNow(UUID locationId) {
    if (settings.find().filter(GiftCardSettings::isSoldOnline).isEmpty()) {
      return Optional.empty();
    }
    return locations
        .find(locationId)
        .flatMap(location ->
            cardPayments
                .setup(locationId)
                .map(setup -> new Offer(location.currency(), LEAST, MOST, setup)));
  }

  /**
   * The card with a code.
   *
   * @param code as a guest typed it
   * @return the card
   * @throws DomainException with {@link PaymentErrorCode#GIFT_CARD_NOT_FOUND}
   */
  @Transactional(readOnly = true)
  public GiftCard find(String code) {
    return cards
        .findByCodeHash(GiftCardCodes.hash(code))
        .orElseThrow(() ->
            new DomainException(
                PaymentErrorCode.GIFT_CARD_NOT_FOUND,
                "No gift card has this code. Type it again."));
  }

  /**
   * Starts buying a card.
   *
   * @param locationId the location that sells it
   * @param amount what goes on it
   * @param buyer who pays
   * @param gift whom it is for, or {@code null} for the buyer
   * @param requestKey the website's own key for the purchase, so that one sent again starts no
   *     second payment; empty when it sends none
   * @return what the page needs to take the payment
   * @throws DomainException with {@link PaymentErrorCode#GIFT_CARDS_NOT_SOLD}, {@link
   *     PaymentErrorCode#GIFT_CARD_AMOUNT_INVALID}, {@link
   *     PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}, or {@link
   *     IdempotencyErrorCode#IDEMPOTENCY_KEY_REUSED} when the key came with another purchase
   */
  public Start start(
      UUID locationId,
      BigDecimal amount,
      Buyer buyer,
      @Nullable Gift gift,
      Optional<String> requestKey) {
    Offer offer =
        inTransaction(() -> offerNow(locationId))
            .orElseThrow(() ->
                new DomainException(
                    PaymentErrorCode.GIFT_CARDS_NOT_SOLD,
                    "This restaurant doesn't sell gift cards here now."));
    if (amount.compareTo(LEAST) < 0 || amount.compareTo(MOST) > 0) {
      throw new DomainException(
          PaymentErrorCode.GIFT_CARD_AMOUNT_INVALID,
          "A gift card is for %s to %s.".formatted(LEAST.toPlainString(), MOST.toPlainString()));
    }
    Currency currency = offer.currency();
    Money price = new Money(amount.setScale(currency.getDefaultFractionDigits()), currency);
    GiftCardPurchase purchase =
        started(new GiftCardPurchase(locationId, price, buyer, gift), requestKey);
    // Asked for again, Stripe answers with the payment that the first request made.
    Intent intent =
        purchase
            .getExternalId()
            .flatMap(id -> stripe.retrieve(locationId, id))
            .orElseGet(() -> stripe.createForGiftCard(TenantContext.require(), purchase));
    inTransaction(() -> {
      GiftCardPurchase latest = purchases.findLockedById(purchase.getId()).orElseThrow();
      latest.isPaidWith(intent.id());
      return purchases.saveAndFlush(latest);
    });
    return new Start(purchase.getId(), intent.clientSecret(), price, offer.setup());
  }

  /**
   * How a purchase stands. While the payment is not known here, Stripe is asked, so that the page
   * need not wait for the webhook.
   *
   * @param purchaseId the purchase, which only its buyer's browser knows
   * @return how it stands
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND}
   */
  public Standing standing(UUID purchaseId) {
    GiftCardPurchase purchase = purchases.findById(purchaseId).orElseThrow(this::unknown);
    PaymentStatus status = PaymentStatus.SUCCEEDED;
    if (purchase.getPaidAt().isEmpty()) {
      Optional<Intent> intent =
          purchase.getExternalId().flatMap(id -> stripe.retrieve(purchase.getLocationId(), id));
      status = intent.map(Intent::status).orElse(PaymentStatus.REQUIRES_PAYMENT_METHOD);
      if (status == PaymentStatus.SUCCEEDED) {
        ReportedPayment reported = intent.orElseThrow().payment();
        transactions.executeWithoutResult(done -> settle(reported));
      }
    }
    return new Standing(
        status,
        purchase.getAmount(),
        purchase.getGift().map(Gift::email).orElse(purchase.getBuyer().email()));
  }

  /**
   * Applies Stripe's word on a payment that bought a card. Told twice, one card is made.
   *
   * @param reported the payment
   * @return whether it is the payment of a purchase of this tenant
   */
  @Transactional
  public boolean settle(ReportedPayment reported) {
    Optional<GiftCardPurchase> found =
        Optional.ofNullable(reported.metadata().get(PaymentVerification.GIFT_CARD_PURCHASE_ID))
            .flatMap(GiftCardPurchases::uuid)
            .flatMap(purchases::findLockedById);
    if (found.isEmpty()) {
      return false;
    }
    GiftCardPurchase purchase = found.get();
    if (reported.status() != PaymentStatus.SUCCEEDED || purchase.getPaidAt().isPresent()) {
      return true;
    }
    if (!purchase.isPaidWith(reported.externalId()) || !isFor(purchase, reported)) {
      LOG.error(
          "Payment {} does not match gift card purchase {}; no card was made",
          reported.externalId(),
          purchase.getId());
      audit("GIFT_CARD_PAYMENT_MISMATCHED", AuditEvent.Outcome.FAILURE, purchase.getId());
      return true;
    }
    Money price = purchase.getAmount();
    GiftCard card =
        new GiftCard(
            purchase.getLocationId(),
            codes.next(),
            price.currency(),
            purchase.getGift().map(Gift::name).orElse(purchase.getBuyer().name()));
    card.add(price);
    GiftCard saved = cards.saveAndFlush(card);
    entries.saveAndFlush(
        GiftCardEntry.online(
            saved,
            GiftCardEntryKind.SOLD,
            price,
            new GiftCardEntry.Where(purchase.getLocationId(), null, null)));
    purchase.paid(saved, clock.instant());
    purchases.saveAndFlush(purchase);
    audit("GIFT_CARD_BOUGHT", AuditEvent.Outcome.SUCCESS, saved.getId());
    events.publishEvent(new GiftCardBought(purchase.getId(), purchase.getId(), true));
    return true;
  }

  /**
   * Stops a card whose buyer told their bank that they didn't buy it. A manager can unblock it once
   * the bank decided.
   *
   * @param reported the dispute
   * @return whether it is about the payment of a purchase of this tenant
   */
  @Transactional
  public boolean disputed(ReportedDispute reported) {
    Optional<GiftCardPurchase> purchase = purchases.findByExternalId(reported.paymentIntentId());
    purchase
        .flatMap(GiftCardPurchase::getGiftCardId)
        .flatMap(cards::findLockedById)
        .filter(card -> !SETTLED_FOR_US.contains(reported.status()) && card.block(clock.instant()))
        .ifPresent(card -> {
          cards.saveAndFlush(card);
          LOG.warn("Gift card {} is blocked: its payment is disputed", card.getId());
          audit("GIFT_CARD_BLOCKED", AuditEvent.Outcome.SUCCESS, card.getId());
        });
    return purchase.isPresent();
  }

  private static boolean isFor(GiftCardPurchase purchase, ReportedPayment reported) {
    Map<String, String> names = reported.metadata();
    return TenantContext.require().toString().equals(names.get(PaymentVerification.TENANT_ID))
        && purchase.getLocationId().toString().equals(names.get(PaymentVerification.LOCATION_ID))
        && reported.currency().equals(purchase.getAmount().currency())
        && reported.amountMinor() == ReportedPayment.minorUnits(purchase.getAmount());
  }

  private static Optional<UUID> uuid(String text) {
    try {
      return Optional.of(UUID.fromString(text));
    } catch (IllegalArgumentException notOurs) {
      return Optional.empty();
    }
  }

  /** Saves a new purchase, or finds the one that the same request started before. */
  private GiftCardPurchase started(GiftCardPurchase asked, Optional<String> requestKey) {
    if (requestKey.isEmpty()) {
      return inTransaction(() -> purchases.saveAndFlush(asked));
    }
    String key = requestKey.get();
    Optional<GiftCardPurchase> earlier = purchases.findByRequestKey(key);
    if (earlier.isEmpty()) {
      try {
        return inTransaction(() -> purchases.saveAndFlush(asked.asked(key)));
      } catch (DataIntegrityViolationException e) {
        if (!UniqueConstraints.violates(e, "uq_gift_card_purchases_tenant_id_request_key")) {
          throw e;
        }
        earlier = purchases.findByRequestKey(key);
      }
    }
    return earlier
        .filter(purchase -> purchase.isSameAs(asked))
        .orElseThrow(() ->
            new DomainException(
                IdempotencyErrorCode.IDEMPOTENCY_KEY_REUSED,
                "This key was sent with another purchase. Send a new one."));
  }

  private <T> T inTransaction(Supplier<T> work) {
    return transactions.execute(status -> work.get());
  }

  private DomainException unknown() {
    return new DomainException(PlatformErrorCode.NOT_FOUND, "No such gift card purchase.");
  }

  private void audit(String action, AuditEvent.Outcome outcome, UUID id) {
    events.publishEvent(new AuditEvent(action, outcome, null, "gift_card", id.toString()));
  }

  /**
   * What a website sells.
   *
   * @param currency what guests pay in
   * @param least the smallest amount
   * @param most the largest
   * @param setup what Stripe.js starts with
   */
  public record Offer(Currency currency, BigDecimal least, BigDecimal most, CardSetup setup) {}

  /**
   * A purchase that waits for its payment.
   *
   * @param purchaseId the purchase
   * @param clientSecret what the browser confirms the payment with
   * @param amount what it costs
   * @param setup what Stripe.js starts with
   */
  public record Start(UUID purchaseId, String clientSecret, Money amount, CardSetup setup) {

    /** Leaves the client secret out of logs. */
    @Override
    public String toString() {
      return "Start[purchaseId=" + purchaseId + "]";
    }
  }

  /**
   * How a purchase stands.
   *
   * @param status its payment
   * @param amount what it costs
   * @param sentTo where the code goes
   */
  public record Standing(PaymentStatus status, Money amount, String sentTo) {}
}
