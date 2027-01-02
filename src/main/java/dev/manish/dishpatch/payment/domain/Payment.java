package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/**
 * One attempt to collect an order's total (KAN-111), through the location's payment provider or in
 * cash at a till (KAN-375), which always succeeds. The amount is copied from the order when the
 * attempt starts, and changes only when a credit card surcharge is charged just before the payment
 * is confirmed (KAN-238).
 */
@Entity
@Table(name = "payments")
public class Payment extends TenantOwnedEntity {

  static final int MAX_FLAG_REASON = 500;

  /** Joins a dispute to the earlier reason it keeps after it. */
  private static final String EARLIER = " Earlier: ";

  /** Why a cancelled attempt that Stripe later reports as succeeded is flagged. */
  public static final String SUCCEEDED_AFTER_CANCEL =
      """
      Stripe reports this attempt succeeded after it was ended here as cancelled; \
      the money was collected and the order is paid.\
      """;

  @Column(nullable = false, updatable = false)
  private UUID orderId;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private int attempt;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private PaymentProvider provider;

  // Every provider but cash has one.
  @Column(updatable = false)
  private String externalId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private PaymentStatus status;

  // Changes only when a credit card surcharge is charged before confirmation (KAN-238).
  @Column(nullable = false)
  private BigDecimal amount;

  @Column(nullable = false, updatable = false)
  private String currency;

  @Column(nullable = false, updatable = false)
  private BigDecimal applicationFee;

  private String applicationFeeId;

  @Column(nullable = false, updatable = false)
  private BigDecimal estimatedProcessingFee;

  private String chargeId;

  private String balanceTransactionId;

  private BigDecimal actualProcessingFee;

  private BigDecimal processingFeeDifference;

  private String flagReason;

  private Instant flaggedAt;

  private Instant flagResolvedAt;

  private UUID flagResolvedBy;

  private String flagResolution;

  @Column(updatable = false)
  private UUID takenBy;

  @Column(updatable = false)
  private UUID deviceId;

  @Column(updatable = false)
  private UUID drawerSessionId;

  @Column(updatable = false)
  private BigDecimal cashGiven;

  // Of the card machine's slip, the card's last four digits or the delivery service's order. Only a
  // reader's comes later, once Stripe says which card the guest used.
  @Column(name = "card_reference")
  private String reference;

  @Column(name = "card_application")
  private String cardApplication;

  @Column(updatable = false)
  private UUID customTenderId;

  @Column(updatable = false)
  private UUID giftCardId;

  // Part of the amount; only a card machine and a reader take one.
  @Column(nullable = false)
  private BigDecimal tip;

  // Which units of which lines a guest paid for who paid for their own dishes, by the line's id.
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(updatable = false)
  private Map<UUID, Integer> paidItems;

  // The payment that this one puts right, and who did so.
  @Column(updatable = false)
  private UUID correctsId;

  @Column(updatable = false)
  private UUID correctedBy;

  // The reader the payment went to, and the till's key for the request that started it.
  @Column(updatable = false)
  private String cardReaderId;

  @Column(updatable = false)
  private String requestKey;

  // Stripe's account that collects it. Empty for a payment that Stripe has no part in.
  private String providerAccountId;

  // False once the money turned out to pay for nothing, and so goes back.
  @Column(nullable = false)
  private boolean counted = true;

  private Instant confirmingUntil;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate. */
  protected Payment() {}

  private Payment(
      UUID orderId,
      UUID locationId,
      int attempt,
      PaymentProvider provider,
      @Nullable String externalId,
      PaymentStatus status,
      Money amount,
      Money applicationFee,
      Money estimatedProcessingFee) {
    if (attempt < 1) {
      throw new IllegalArgumentException("Attempts count from 1");
    }
    this.orderId = Objects.requireNonNull(orderId, "orderId");
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.attempt = attempt;
    this.provider = provider;
    this.externalId = externalId;
    this.status = Objects.requireNonNull(status, "status");
    this.amount = amount.amount();
    this.currency = amount.currency().getCurrencyCode();
    if (!applicationFee.currency().equals(amount.currency()) || applicationFee.isNegative()) {
      throw new IllegalArgumentException("The application fee is in the payment's currency");
    }
    this.applicationFee = applicationFee.amount();
    if (!estimatedProcessingFee.currency().equals(amount.currency())
        || estimatedProcessingFee.isNegative()) {
      throw new IllegalArgumentException("The estimated fee is in the payment's currency");
    }
    this.estimatedProcessingFee = estimatedProcessingFee.amount();
    this.tip = BigDecimal.ZERO.setScale(amount.currency().getDefaultFractionDigits());
  }

  /**
   * Records a Stripe PaymentIntent created for an order.
   *
   * @param orderId the order
   * @param locationId the order's location
   * @param attempt which attempt this is, from 1
   * @param intentId the PaymentIntent id
   * @param status the PaymentIntent's status
   * @param amount the amount it collects
   * @return the payment, not yet saved
   */
  public static Payment stripe(
      UUID orderId,
      UUID locationId,
      int attempt,
      String intentId,
      PaymentStatus status,
      Money amount) {
    Money zero = Money.zero(amount.currency());
    return stripe(orderId, locationId, attempt, intentId, status, amount, zero, zero);
  }

  /**
   * Records a Stripe PaymentIntent created for an order with Dishpatch's application fee (KAN-222).
   *
   * @param orderId the order
   * @param locationId the order's location
   * @param attempt which attempt this is, from 1
   * @param intentId the PaymentIntent id
   * @param status the PaymentIntent's status
   * @param amount the amount it collects
   * @param applicationFee the application fee it sends Dishpatch; zero for none
   * @param estimatedProcessingFee the processor's fee the order's snapshot estimated (KAN-225)
   * @return the payment, not yet saved
   */
  public static Payment stripe(
      UUID orderId,
      UUID locationId,
      int attempt,
      String intentId,
      PaymentStatus status,
      Money amount,
      Money applicationFee,
      Money estimatedProcessingFee) {
    return new Payment(
        orderId,
        locationId,
        attempt,
        PaymentProvider.STRIPE,
        Objects.requireNonNull(intentId, "intentId"),
        status,
        amount,
        applicationFee,
        estimatedProcessingFee);
  }

  /**
   * Records an order's total, or a part of it, taken in cash at a till (KAN-375). It carries no
   * fee. It is the order's first attempt until {@link #asPart} says otherwise.
   *
   * @param orderId the order
   * @param amount the order's total, or the part this pays
   * @param given what the guest handed over
   * @param takenBy the staff member who took it
   * @param drawer the open drawer it went into
   * @return the payment, not yet saved
   * @throws IllegalArgumentException if the guest gave less than the amount
   */
  public static Payment cash(
      UUID orderId, Money amount, Money given, UUID takenBy, DrawerSession drawer) {
    if (amount.isGreaterThan(given)) {
      throw new IllegalArgumentException("Cash pays the whole amount");
    }
    Money zero = Money.zero(amount.currency());
    Payment payment =
        new Payment(
            orderId,
            drawer.getLocationId(),
            1,
            PaymentProvider.CASH,
            null,
            PaymentStatus.SUCCEEDED,
            amount,
            zero,
            zero);
    payment.takenBy = Objects.requireNonNull(takenBy, "takenBy");
    payment.deviceId = drawer.getDeviceId();
    payment.drawerSessionId = Objects.requireNonNull(drawer.getId(), "drawer id");
    payment.cashGiven = given.amount();
    return payment;
  }

  /**
   * Records a payment that is about to go to a card reader (KAN-374). It becomes one that counts
   * once Stripe says that the card was charged.
   *
   * @param orderId the order
   * @param locationId the order's location
   * @param intentId the PaymentIntent id
   * @param amount what the reader asks for, before a tip that the guest adds on it
   * @param applicationFee the application fee it sends the platform; zero for none
   * @param reader the reader and the till's key for the request
   * @param takenBy the staff member who started it
   * @param deviceId the paired till they started it on
   * @return the payment, not yet saved
   */
  @SuppressWarnings("checkstyle:ParameterNumber") // each is a separate fact about the payment
  public static Payment onReader(
      UUID orderId,
      UUID locationId,
      String intentId,
      Money amount,
      Money applicationFee,
      OnReader reader,
      UUID takenBy,
      UUID deviceId) {
    Payment payment =
        new Payment(
            orderId,
            locationId,
            1,
            PaymentProvider.CARD_READER,
            Objects.requireNonNull(intentId, "intentId"),
            PaymentStatus.REQUIRES_PAYMENT_METHOD,
            amount,
            applicationFee,
            Money.zero(amount.currency()));
    payment.cardReaderId = reader.readerId();
    payment.requestKey = reader.requestKey();
    payment.takenBy = Objects.requireNonNull(takenBy, "takenBy");
    payment.deviceId = Objects.requireNonNull(deviceId, "deviceId");
    return payment;
  }

  /**
   * Notes the tip that the guest added on the reader. The amount grows by it.
   *
   * @param added the tip; zero for none
   * @throws IllegalStateException if it is no payment on a reader, or has a tip already
   */
  public void tippedOnReader(Money added) {
    if (!isOnReader() || tip.signum() != 0) {
      throw new IllegalStateException("Only a new payment on a reader takes a tip there");
    }
    tip = added.amount();
    amount = amount.add(added.amount());
  }

  /**
   * Notes which card the guest held to the reader.
   *
   * @param card the card, as Stripe reports it with the charge
   */
  public void recordCard(CardOnReader card) {
    if (!isOnReader()) {
      throw new IllegalStateException("Only a payment on a reader has a card held to it");
    }
    reference = card.card();
    cardApplication = card.application().orElse(cardApplication);
  }

  /**
   * Whether the guest holds their card to a reader at the till (KAN-374).
   *
   * @return true for one that Stripe charges through a reader
   */
  public boolean isOnReader() {
    return provider == PaymentProvider.CARD_READER;
  }

  /**
   * The reader the payment went to.
   *
   * @return Stripe's id for it, or empty for any other payment
   */
  public Optional<String> getCardReaderId() {
    return Optional.ofNullable(cardReaderId);
  }

  /**
   * Records an order's total that staff charged on the restaurant's own card machine, or that a
   * delivery service collected (KAN-460), as {@link #cash} does.
   *
   * @param orderId the order
   * @param locationId the order's location
   * @param provider the card machine or the delivery service; {@link #customTender} records the
   *     location's own ways to pay
   * @param amount the order's total
   * @param reference the slip's number, the card's last four digits or the service's order number,
   *     or {@code null}
   * @param takenBy the staff member who charged or recorded it
   * @param deviceId the paired till they recorded it on
   * @return the payment, not yet saved
   */
  public static Payment outsideDrawer(
      UUID orderId,
      UUID locationId,
      PaymentProvider provider,
      Money amount,
      @Nullable String reference,
      UUID takenBy,
      UUID deviceId) {
    if (provider != PaymentProvider.CARD_MACHINE && !provider.isDeliveryService()) {
      throw new IllegalArgumentException("%s is not recorded by hand".formatted(provider));
    }
    return recorded(orderId, locationId, provider, amount, reference, takenBy, deviceId);
  }

  /**
   * Records an order's total paid with one of the location's own ways to pay (KAN-461), as {@link
   * #outsideDrawer} does.
   *
   * @param orderId the order
   * @param locationId the order's location
   * @param tender the way to pay
   * @param amount the order's total
   * @param reference such as the voucher's number, or {@code null}
   * @param takenBy the staff member who recorded it
   * @param deviceId the paired till they recorded it on
   * @return the payment, not yet saved
   */
  public static Payment customTender(
      UUID orderId,
      UUID locationId,
      CustomTender tender,
      Money amount,
      @Nullable String reference,
      UUID takenBy,
      UUID deviceId) {
    Payment payment =
        recorded(
            orderId,
            locationId,
            PaymentProvider.CUSTOM_TENDER,
            amount,
            reference,
            takenBy,
            deviceId);
    payment.customTenderId = Objects.requireNonNull(tender.getId(), "tender id");
    return payment;
  }

  /**
   * A payment with the restaurant's own gift card (KAN-500), from a till.
   *
   * @param orderId the order
   * @param locationId the till's location
   * @param card the card
   * @param amount what it pays
   * @param takenBy the staff member
   * @param deviceId the paired till
   * @return the payment, not yet saved
   */
  public static Payment giftCard(
      UUID orderId, UUID locationId, GiftCard card, Money amount, UUID takenBy, UUID deviceId) {
    Payment payment =
        recorded(
            orderId,
            locationId,
            PaymentProvider.GIFT_CARD,
            amount,
            card.getLastFour(),
            takenBy,
            deviceId);
    payment.giftCardId = Objects.requireNonNull(card.getId(), "card id");
    return payment;
  }

  private static Payment recorded(
      UUID orderId,
      UUID locationId,
      PaymentProvider provider,
      Money amount,
      @Nullable String reference,
      UUID takenBy,
      UUID deviceId) {
    Money zero = Money.zero(amount.currency());
    Payment payment =
        new Payment(
            orderId, locationId, 1, provider, null, PaymentStatus.SUCCEEDED, amount, zero, zero);
    payment.takenBy = Objects.requireNonNull(takenBy, "takenBy");
    payment.deviceId = Objects.requireNonNull(deviceId, "deviceId");
    payment.reference = reference;
    return payment;
  }

  /**
   * Makes this one of an order's several payments at a till. Call it before saving.
   *
   * @param number which one it is, from 1, counting those that were put right
   * @param items the units per order line that the guest pays for; empty when they pay an amount
   * @return this payment
   */
  public Payment asPart(int number, Map<UUID, Integer> items) {
    requireUnsaved();
    if (number < 1) {
      throw new IllegalArgumentException("Attempts count from 1");
    }
    this.attempt = number;
    this.paidItems = items.isEmpty() ? null : Map.copyOf(items);
    return this;
  }

  /**
   * Says that this replaces a payment that staff recorded with the wrong way to pay. Call it before
   * saving, and {@link #replaced} on the other one.
   *
   * @param wrong the payment as it was recorded
   * @param by the manager or owner who puts it right
   * @return this payment
   */
  public Payment correcting(Payment wrong, UUID by) {
    requireUnsaved();
    this.correctsId = Objects.requireNonNull(wrong.getId(), "payment id");
    this.correctedBy = Objects.requireNonNull(by, "by");
    return this;
  }

  private void requireUnsaved() {
    if (getId() != null || isOnline()) {
      throw new IllegalStateException("Only a new payment at a till is made so");
    }
  }

  /**
   * Ends this payment because another one records it with the right way to pay. No money moves.
   *
   * @throws IllegalStateException if it is not a payment at a till that still counts
   */
  public void replaced() {
    if (isOnline() || status != PaymentStatus.SUCCEEDED) {
      throw new IllegalStateException("Only a payment taken at a till is put right");
    }
    status = PaymentStatus.CANCELED;
  }

  /**
   * Notes the tip that the guest left on the card machine, which the amount includes.
   *
   * @param latest the whole tip; zero for none
   * @return how much more it is than before, negative for less
   * @throws IllegalStateException if the payment was not taken on a card machine
   */
  public Money changeTip(Money latest) {
    if (provider != PaymentProvider.CARD_MACHINE || status != PaymentStatus.SUCCEEDED) {
      throw new IllegalStateException("Only a payment on the card machine takes a tip");
    }
    Money more = latest.minus(getTip());
    if (latest.isNegative()) {
      throw new IllegalArgumentException("A tip is not negative");
    }
    tip = latest.amount();
    amount = amount.add(more.amount());
    return more;
  }

  /** Forgets the tip of a payment that went back with it, whose amount stays as it was. */
  public void tipWentBack() {
    tip = BigDecimal.ZERO.setScale(tip.scale());
  }

  /**
   * The tip in the amount.
   *
   * @return the tip; zero for none
   */
  public Money getTip() {
    return new Money(tip, currencyUnit());
  }

  /**
   * Which dishes the guest paid for.
   *
   * @return the units per order line; empty when they paid an amount
   */
  public Map<UUID, Integer> getPaidItems() {
    return paidItems == null ? Map.of() : Map.copyOf(paidItems);
  }

  /**
   * The payment that this one puts right.
   *
   * @return its id, or empty for a payment that was recorded right
   */
  public Optional<UUID> getCorrectsId() {
    return Optional.ofNullable(correctsId);
  }

  /**
   * The gift card that paid.
   *
   * @return its id, or empty for any other way
   */
  public Optional<UUID> getGiftCardId() {
    return Optional.ofNullable(giftCardId);
  }

  /**
   * Which of the location's own ways to pay it was made with.
   *
   * @return the way to pay, or empty for any other
   */
  public Optional<UUID> getCustomTenderId() {
    return Optional.ofNullable(customTenderId);
  }

  /**
   * Notes Stripe's id for the payment's charge (KAN-225). A repeat changes nothing.
   *
   * @param id the charge's id, such as {@code ch_123}
   * @return true if the id was new
   * @throws IllegalStateException if the payment already has another charge
   */
  public boolean recordCharge(String id) {
    Objects.requireNonNull(id, "id");
    if (id.equals(chargeId)) {
      return false;
    }
    if (chargeId != null) {
      throw new IllegalStateException("The payment already has charge %s".formatted(chargeId));
    }
    chargeId = id;
    return true;
  }

  /**
   * Records what the processor really charged for the payment (KAN-225), from the charge's balance
   * transaction, and its difference from the order's estimate. It is recorded once.
   *
   * @param transactionId the balance transaction's id, such as {@code txn_123}
   * @param actual the processor's own fee, without Dishpatch's application fee
   * @return true if nothing was recorded before
   */
  public boolean recordProcessingFee(String transactionId, Money actual) {
    Objects.requireNonNull(transactionId, "transactionId");
    if (balanceTransactionId != null) {
      return false;
    }
    if (!actual.currency().getCurrencyCode().equals(currency) || actual.isNegative()) {
      throw new IllegalArgumentException("The processing fee is in the payment's currency");
    }
    balanceTransactionId = transactionId;
    actualProcessingFee = actual.amount();
    processingFeeDifference = actual.amount().subtract(estimatedProcessingFee);
    return true;
  }

  /**
   * Stripe's id for the payment's charge.
   *
   * @return such as {@code ch_123}, or empty until Stripe reports it
   */
  public Optional<String> getChargeId() {
    return Optional.ofNullable(chargeId);
  }

  /**
   * What the processor really charged for the payment.
   *
   * @return the fee, or empty until Stripe reports the charge's balance transaction
   */
  public Optional<Money> getActualProcessingFee() {
    return Optional.ofNullable(actualProcessingFee).map(fee -> new Money(fee, currencyUnit()));
  }

  /**
   * How much more the processor charged than the order's estimate; negative when it charged less.
   *
   * @return the difference, or empty until the actual fee is known
   */
  public Optional<BigDecimal> getProcessingFeeDifference() {
    return Optional.ofNullable(processingFeeDifference);
  }

  /**
   * The processor's fee the order's snapshot estimated.
   *
   * @return the estimate
   */
  public Money getEstimatedProcessingFee() {
    return new Money(estimatedProcessingFee, currencyUnit());
  }

  private Currency currencyUnit() {
    return Currency.getInstance(currency);
  }

  /**
   * Notes Stripe's id for the application fee once Stripe created it with the charge. A repeat
   * changes nothing. Stripe is the record of which fee it created, so the id is kept even on a
   * payment that sent none; refusing it would only make Stripe retry the event.
   *
   * @param feeId the application fee's id, such as {@code fee_123}
   * @return true if the id was new
   * @throws IllegalStateException if the payment already has another id
   */
  public boolean recordApplicationFeeId(String feeId) {
    Objects.requireNonNull(feeId, "feeId");
    if (feeId.equals(applicationFeeId)) {
      return false;
    }
    if (applicationFeeId != null) {
      throw new IllegalStateException(
          "The payment already has application fee %s".formatted(applicationFeeId));
    }
    applicationFeeId = feeId;
    return true;
  }

  /**
   * The application fee the payment sends Dishpatch.
   *
   * @return the fee; zero when there is none
   */
  public Money getApplicationFee() {
    return new Money(applicationFee, Currency.getInstance(currency));
  }

  /**
   * Stripe's id for the application fee.
   *
   * @return such as {@code fee_123}, or empty until Stripe reports it
   */
  public Optional<String> getApplicationFeeId() {
    return Optional.ofNullable(applicationFeeId);
  }

  /**
   * Collects a new amount, the order's total once the paying card's surcharge is known (KAN-238).
   * Only an attempt still waiting for its card can change.
   *
   * @param latest the order's total
   * @throws IllegalStateException if the attempt is no longer waiting for a card, or the currency
   *     differs
   */
  public void reprice(Money latest) {
    Objects.requireNonNull(latest, "latest");
    if (!latest.currency().getCurrencyCode().equals(currency)) {
      throw new IllegalStateException("A payment keeps its currency");
    }
    if (status != PaymentStatus.REQUIRES_PAYMENT_METHOD
        && status != PaymentStatus.REQUIRES_CONFIRMATION) {
      throw new IllegalStateException("Only a payment waiting for its card can change its amount");
    }
    amount = latest.amount();
  }

  /**
   * Notes the provider's latest status. A succeeded or cancelled payment is finished, so a late
   * report of an earlier status, delivered out of order, changes nothing.
   *
   * @param latest the status the provider reports
   * @return true if the status changed
   */
  public boolean update(PaymentStatus latest) {
    Objects.requireNonNull(latest, "latest");
    if (status == latest || status.isTerminal()) {
      return false;
    }
    status = latest;
    return true;
  }

  /**
   * Flags the payment for staff, such as when the provider's report does not match the order or the
   * customer disputed it. The first flag is kept, so a repeat changes nothing, and the same report
   * arriving again after staff resolved it does not reopen it (KAN-257): only a different reason
   * reopens a resolved flag.
   *
   * @param reason why, in words for staff
   * @param at when it was found
   * @return true if the payment was not flagged before
   */
  public boolean flag(String reason, Instant at) {
    requireReason(reason);
    if (hasOpenFlag() || reportedBefore(reason)) {
      // Already open, or a report staff already resolved: neither reopens (KAN-257).
      return false;
    }
    this.flagReason = reason;
    this.flaggedAt = Objects.requireNonNull(at, "at");
    this.flagResolvedAt = null;
    this.flagResolvedBy = null;
    this.flagResolution = null;
    return true;
  }

  /**
   * Whether the reason is one of the reports the flag holds: the lead one, or one a dispute kept
   * after it as "Earlier:". A report cut short to fit is not matched, so it can reopen the flag.
   */
  private boolean reportedBefore(String reason) {
    if (flagReason == null) {
      return false;
    }
    String reports = "%s%s%s".formatted(EARLIER, flagReason, EARLIER);
    return reports.contains("%s%s%s".formatted(EARLIER, reason, EARLIER));
  }

  /**
   * Flags an attempt ended here as cancelled that the provider then reports as succeeded. The
   * payment stays cancelled, since a cancelled payment is final, and the flag tells staff the money
   * was collected anyway.
   *
   * @param at when the success arrived
   * @return true if this flagged the payment
   */
  public boolean flagSucceededAfterCancel(Instant at) {
    return status == PaymentStatus.CANCELED && flag(SUCCEEDED_AFTER_CANCEL, at);
  }

  /**
   * Flags the payment for something staff must see even when another flag is open: a dispute with
   * the customer's bank, or a refund that did not go through (KAN-334). Unlike {@link #flag}, it is
   * never hidden behind an earlier flag: it takes the lead and keeps the earlier reason after it,
   * cut to fit, so staff see both. A repeat of the same report changes nothing.
   *
   * @param reason what happened, in words for staff
   * @param at when it arrived
   * @return true if the flag changed
   */
  public boolean flagInFront(String reason, Instant at) {
    if (!hasOpenFlag()) {
      if (flagReason != null && flagReason.startsWith(reason)) {
        // The same report staff already resolved does not reopen the flag (KAN-257).
        return false;
      }
      return flag(reason, at);
    }
    if (flagReason.startsWith(reason) || reportedBefore(reason)) {
      return false;
    }
    requireReason(reason);
    String combined = "%s%s%s".formatted(reason, EARLIER, flagReason);
    this.flagReason = combined.substring(0, Math.min(combined.length(), MAX_FLAG_REASON));
    this.flaggedAt = Objects.requireNonNull(at, "at");
    return true;
  }

  /**
   * Resolves the flag, recording who dealt with it and how (KAN-257). The flag reason is kept, so
   * the record of what was wrong stays.
   *
   * @param resolution what staff did, in words
   * @param by the staff member
   * @param at when
   * @return true if this resolved an open flag; false when there is none or it was resolved
   */
  public boolean resolveFlag(String resolution, UUID by, Instant at) {
    if (flagReason == null || flagResolvedAt != null) {
      return false;
    }
    requireReason(resolution);
    this.flagResolution = resolution.strip();
    this.flagResolvedBy = Objects.requireNonNull(by, "by");
    this.flagResolvedAt = Objects.requireNonNull(at, "at");
    return true;
  }

  /** Whether the payment has a flag staff still have to deal with. */
  public boolean hasOpenFlag() {
    return flagReason != null && flagResolvedAt == null;
  }

  private static void requireReason(String reason) {
    if (reason.isBlank() || reason.length() > MAX_FLAG_REASON) {
      throw new IllegalArgumentException("A flag needs a reason of at most 500 characters");
    }
  }

  /**
   * Why the payment was flagged for staff.
   *
   * @return the reason, or empty when it is not flagged
   */
  public Optional<String> getFlagReason() {
    return Optional.ofNullable(flagReason);
  }

  /**
   * When the payment was flagged.
   *
   * @return the time, or empty when it is not flagged
   */
  public Optional<Instant> getFlaggedAt() {
    return Optional.ofNullable(flaggedAt);
  }

  /** When the flag was resolved, or empty while it is open or was never raised. */
  public Optional<Instant> getFlagResolvedAt() {
    return Optional.ofNullable(flagResolvedAt);
  }

  /** Who resolved the flag, or empty while it is open. */
  public Optional<UUID> getFlagResolvedBy() {
    return Optional.ofNullable(flagResolvedBy);
  }

  /** How staff resolved the flag, or empty while it is open. */
  public Optional<String> getFlagResolution() {
    return Optional.ofNullable(flagResolution);
  }

  /**
   * Whether the customer can still complete this attempt. A cancelled attempt is finished and a new
   * attempt replaces it.
   *
   * @return false once cancelled, or once its money goes back because it pays for nothing
   */
  public boolean isLive() {
    return status != PaymentStatus.CANCELED && counted;
  }

  /**
   * Notes the Stripe account that collects the payment.
   *
   * @param accountId Stripe's id for it, such as {@code acct_123}; {@code null} when unknown
   * @return this payment
   */
  public Payment collectedBy(@Nullable String accountId) {
    providerAccountId = accountId;
    return this;
  }

  /**
   * The Stripe account that collects the payment.
   *
   * @return Stripe's id for it, or empty for a payment that Stripe has no part in
   */
  public Optional<String> getProviderAccountId() {
    return Optional.ofNullable(providerAccountId);
  }

  /**
   * Whether the payment counts for its order.
   *
   * @return false for money that came on top of what the order costs, or was not what it came to,
   *     and goes back to the card
   */
  public boolean isCounted() {
    return counted;
  }

  /**
   * Says that the payment pays for nothing, so that its order needs another one, or has one.
   *
   * @return whether it counted until now
   */
  public boolean countsForNothing() {
    boolean before = counted;
    counted = false;
    return before;
  }

  /**
   * Keeps the payment for one card while that card is priced and charged, so that two cards entered
   * at once don't change each other's amount.
   *
   * @param now the time
   * @param until when the payment is free again, should nobody say so
   * @return false when another card is being charged now
   */
  public boolean confirming(Instant now, Instant until) {
    if (confirmingUntil != null && now.isBefore(confirmingUntil)) {
      return false;
    }
    confirmingUntil = Objects.requireNonNull(until, "until");
    return true;
  }

  /**
   * The order.
   *
   * @return the order id
   */
  public UUID getOrderId() {
    return orderId;
  }

  /**
   * The order's location.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * Which attempt this is.
   *
   * @return the attempt, from 1
   */
  public int getAttempt() {
    return attempt;
  }

  /**
   * The provider.
   *
   * @return the provider
   */
  public PaymentProvider getProvider() {
    return provider;
  }

  /**
   * Whether the money arrived online through Stripe, so it goes back that way too.
   *
   * @return false for a payment taken at a till
   */
  public boolean isOnline() {
    return provider == PaymentProvider.STRIPE;
  }

  /**
   * What staff noted of a payment on the card machine or to a delivery service, or the card that a
   * guest held to a reader.
   *
   * @return the slip's number, the card's last four digits or the service's order number, or empty
   *     for nothing
   */
  public Optional<String> getReference() {
    return Optional.ofNullable(reference);
  }

  /**
   * The application on the chip of a card that was held to a reader, for a receipt (KAN-374).
   *
   * @return such as {@code Visa Credit, AID A0000000031010}, or empty
   */
  public Optional<String> getCardApplication() {
    return Optional.ofNullable(cardApplication);
  }

  /**
   * The staff member who took the payment at a till.
   *
   * @return the user, or empty for a payment made online
   */
  public Optional<UUID> getTakenBy() {
    return Optional.ofNullable(takenBy);
  }

  /**
   * The paired till that took the payment.
   *
   * @return the device, or empty for a payment made online
   */
  public Optional<UUID> getDeviceId() {
    return Optional.ofNullable(deviceId);
  }

  /**
   * The drawer session the cash belongs to.
   *
   * @return the session, or empty when it was not cash
   */
  public Optional<UUID> getDrawerSessionId() {
    return Optional.ofNullable(drawerSessionId);
  }

  /**
   * What the guest handed over; the change is what is above the amount.
   *
   * @return the cash, or empty when it was not cash
   */
  public Optional<Money> getCashGiven() {
    return Optional.ofNullable(cashGiven).map(given -> new Money(given, currencyUnit()));
  }

  /**
   * The provider's id for this attempt.
   *
   * @return such as a PaymentIntent id; null for cash, which no provider knows of
   */
  public @Nullable String getExternalId() {
    return externalId;
  }

  /**
   * The latest known status.
   *
   * @return the status
   */
  public PaymentStatus getStatus() {
    return status;
  }

  /**
   * The amount this attempt collects.
   *
   * @return the amount
   */
  public Money getAmount() {
    return new Money(amount, Currency.getInstance(currency));
  }

  /**
   * Where a payment on a reader came from.
   *
   * @param readerId Stripe's id for the reader
   * @param requestKey the till's own key for the request, the same each time it is sent
   */
  public record OnReader(String readerId, String requestKey) {

    /** Checks that both are there. */
    public OnReader {
      Objects.requireNonNull(readerId, "readerId");
      Objects.requireNonNull(requestKey, "requestKey");
    }
  }
}
