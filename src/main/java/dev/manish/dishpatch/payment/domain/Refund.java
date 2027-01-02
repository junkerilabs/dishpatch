package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.BatchSize;

/**
 * A refund staff asked for (KAN-117). One of a card payment is recorded as pending in the same
 * transaction that checks it against what is left on the order, then sent to the provider by a
 * worker task, and settled from the provider's answer (KAN-118). One of cash is handed over at the
 * till, so it settles at once (KAN-375).
 */
@Entity
@Table(name = "refunds")
public class Refund extends TenantOwnedEntity {

  static final int MAX_REASON = 500;

  /** The reason recorded for a refund made in the restaurant's Stripe Dashboard. */
  static final String STRIPE_DASHBOARD_REASON = "Refunded in the Stripe Dashboard";

  @Column(nullable = false, updatable = false)
  private UUID orderId;

  @Column(nullable = false, updatable = false)
  private UUID paymentId;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private RefundKind kind;

  @Column(nullable = false, updatable = false)
  private BigDecimal amount;

  @Column(nullable = false, updatable = false)
  private String currency;

  // Decided at settlement from the cumulative settled total (KAN-256); the quote-time value is
  // only a prediction while other refunds are still pending.
  @Column(nullable = false)
  private boolean paidBackInFull;

  @Column(nullable = false, updatable = false)
  private String reason;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private RefundStatus status;

  private String externalId;

  private String failureReason;

  @Column(updatable = false)
  private UUID requestedBy;

  @Column(updatable = false)
  private UUID requestedByOperator;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private RefundSource source;

  @Column(nullable = false)
  private BigDecimal feeReturned;

  private String feeRefundId;

  @Column(updatable = false)
  private UUID deviceId;

  @Column(updatable = false)
  private UUID drawerSessionId;

  @OneToMany(mappedBy = "refund", cascade = CascadeType.ALL)
  @BatchSize(size = 100)
  private List<RefundItem> items = new ArrayList<>();

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate. */
  protected Refund() {}

  private Refund(Payment payment, RefundKind kind, Request request) {
    this(
        payment,
        kind,
        request.amount(),
        request.units(),
        request.paidBackInFull(),
        request.reason(),
        request.requestedBy(),
        RefundSource.DISHPATCH);
    if (request.byOperator()) {
      this.requestedByOperator = request.requestedBy();
      this.requestedBy = null;
    }
  }

  private Refund(
      Payment payment,
      RefundKind kind,
      Money amount,
      Map<UUID, Integer> units,
      boolean paidBackInFull,
      String reason,
      UUID requestedBy,
      RefundSource source) {
    this.orderId = payment.getOrderId();
    this.paymentId = Objects.requireNonNull(payment.getId(), "payment id");
    this.locationId = payment.getLocationId();
    this.kind = Objects.requireNonNull(kind, "kind");
    if (!amount.isGreaterThan(Money.zero(amount.currency()))) {
      throw new IllegalArgumentException("A refund gives back more than nothing");
    }
    this.amount = amount.amount();
    this.currency = amount.currency().getCurrencyCode();
    this.paidBackInFull = paidBackInFull;
    String trimmed = reason.strip();
    if (trimmed.isEmpty() || trimmed.length() > MAX_REASON) {
      throw new IllegalArgumentException("A refund needs a reason of at most 500 characters");
    }
    this.reason = trimmed;
    this.source = Objects.requireNonNull(source, "source");
    boolean byItself = source == RefundSource.DISHPATCH && kind == RefundKind.DIFFERENCE;
    if (!byItself && (source == RefundSource.DISHPATCH) != (requestedBy != null)) {
      throw new IllegalArgumentException("A refund made here names who asked; no other does");
    }
    this.requestedBy = requestedBy;
    this.status = RefundStatus.PENDING;
    this.feeReturned = BigDecimal.ZERO.setScale(amount.currency().getDefaultFractionDigits());
    if (kind == RefundKind.ITEMS && units.isEmpty()) {
      throw new IllegalArgumentException("An item refund names its items");
    }
    units.forEach((line, count) -> items.add(new RefundItem(this, line, count)));
  }

  /**
   * Records a refund of a paid card payment, waiting to be sent to the provider.
   *
   * @param payment the succeeded payment the money goes back to
   * @param kind what the refund gives back
   * @param request the amount, units, reason and who asked
   * @return the refund, not yet saved
   */
  public static Refund request(Payment payment, RefundKind kind, Request request) {
    return new Refund(payment, kind, request);
  }

  /**
   * Records money that a manager or an owner gave back on the restaurant's own card machine, or
   * that a delivery service gave back.
   *
   * @param payment the payment, taken on that machine or by that service
   * @param kind what it gives back
   * @param request the amount, the units, the reason and who
   * @param deviceId the paired till they record it on
   * @return the refund, pending until the caller settles it
   */
  public static Refund outsideDrawer(
      Payment payment, RefundKind kind, Request request, UUID deviceId) {
    Refund refund = new Refund(payment, kind, request);
    refund.deviceId = Objects.requireNonNull(deviceId, "deviceId");
    return refund;
  }

  /**
   * Records a refund of a payment taken in cash (KAN-375), handed over from an open drawer.
   *
   * @param payment the cash payment
   * @param kind what the refund gives back
   * @param request the amount, units, reason and who gives it back
   * @param drawer the open drawer the cash comes out of
   * @return the refund, not yet saved nor settled
   */
  public static Refund inCash(
      Payment payment, RefundKind kind, Request request, DrawerSession drawer) {
    Refund refund = new Refund(payment, kind, request);
    refund.deviceId = drawer.getDeviceId();
    refund.drawerSessionId = Objects.requireNonNull(drawer.getId(), "drawer id");
    return refund;
  }

  /**
   * Notes the till where staff asked for money to go back to a card that a guest held to a reader.
   *
   * @param till the paired till
   */
  public void askedForAt(UUID till) {
    deviceId = Objects.requireNonNull(till, "till");
  }

  /**
   * Gives back a payment that pays for nothing. Nobody asked for it, and its order never counted
   * the money.
   *
   * @param payment the payment
   * @param amount what the card was charged
   * @param reason why, kept with it
   * @return the refund, pending and not yet saved
   */
  public static Refund ofUncounted(Payment payment, Money amount, String reason) {
    return new Refund(
        payment,
        RefundKind.DIFFERENCE,
        amount,
        Map.of(),
        false,
        reason,
        null,
        RefundSource.DISHPATCH);
  }

  /**
   * Records what someone gave back in the restaurant's Stripe Dashboard of a payment that pays for
   * nothing.
   *
   * @param payment the payment
   * @param amount what went back
   * @param externalId Stripe's id for the refund
   * @return the refund, pending and not yet saved
   */
  public static Refund ofUncountedInStripe(Payment payment, Money amount, String externalId) {
    Refund refund =
        new Refund(
            payment,
            RefundKind.DIFFERENCE,
            amount,
            Map.of(),
            false,
            STRIPE_DASHBOARD_REASON,
            null,
            RefundSource.STRIPE_DASHBOARD);
    refund.recordProviderId(externalId);
    return refund;
  }

  /**
   * Records a refund someone made in the restaurant's Stripe Dashboard (KAN-224), which Dishpatch
   * learns of from Stripe's events. It names no staff member and gives back an amount.
   *
   * @param payment the payment the money went back to
   * @param amount what went back
   * @param paidBackInFull whether the customer now has everything back
   * @param externalId the provider's id for the refund
   * @return the refund, pending until settled from the provider's status, not yet saved
   */
  public static Refund madeInStripe(
      Payment payment, Money amount, boolean paidBackInFull, String externalId) {
    Refund refund =
        new Refund(
            payment,
            RefundKind.AMOUNT,
            amount,
            Map.of(),
            paidBackInFull,
            STRIPE_DASHBOARD_REASON,
            null,
            RefundSource.STRIPE_DASHBOARD);
    refund.recordProviderId(externalId);
    return refund;
  }

  /**
   * Records what Dishpatch returned of its fee for this refund. It is recorded once; a repeat
   * changes nothing.
   *
   * @param returned what went back to the restaurant
   * @param refundId the provider's id for the fee refund, empty when nothing went back
   * @return true if nothing was recorded before
   */
  public boolean recordFeeReturn(Money returned, Optional<String> refundId) {
    if (feeRefundId != null || feeReturned.signum() > 0) {
      return false;
    }
    if (!returned.currency().getCurrencyCode().equals(currency) || returned.isNegative()) {
      throw new IllegalArgumentException("The returned fee is in the refund's currency");
    }
    feeReturned = returned.amount();
    feeRefundId = refundId.orElse(null);
    return true;
  }

  /**
   * Notes the provider's id for the refund once it was sent. A repeat with the same id changes
   * nothing.
   *
   * @param id the provider's id, such as {@code re_123}
   * @throws IllegalStateException if the refund already has another provider id
   */
  public void recordProviderId(String id) {
    Objects.requireNonNull(id, "id");
    if (externalId != null && !externalId.equals(id)) {
      throw new IllegalStateException(
          "The refund already has provider id %s".formatted(externalId));
    }
    externalId = id;
  }

  /**
   * Records that the provider gave the money back.
   *
   * @return true if the refund was pending; false for a repeat or a refund already settled
   */
  public boolean succeed() {
    if (status != RefundStatus.PENDING) {
      return false;
    }
    status = RefundStatus.SUCCEEDED;
    return true;
  }

  /**
   * Records that the provider could not give the money back. Stripe can fail a refund it first
   * reported as succeeded, so a succeeded refund can fail too; the caller decides what that means
   * for the order.
   *
   * @param why the provider's reason, or empty
   * @return true if this changed the refund; false for a repeat
   */
  public boolean fail(Optional<String> why) {
    if (status == RefundStatus.FAILED) {
      return false;
    }
    status = RefundStatus.FAILED;
    String text = why.map(String::strip).filter(reason -> !reason.isEmpty()).orElse("unknown");
    failureReason = text.length() > MAX_REASON ? text.substring(0, MAX_REASON) : text;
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
   * The payment the money goes back to.
   *
   * @return the payment id
   */
  public UUID getPaymentId() {
    return paymentId;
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
   * What the refund gives back.
   *
   * @return the kind
   */
  public RefundKind getKind() {
    return kind;
  }

  /**
   * The amount that goes back.
   *
   * @return the amount
   */
  public Money getAmount() {
    return new Money(amount, Currency.getInstance(currency));
  }

  /**
   * Whether the customer then has everything back, fees and tip included.
   *
   * @return true for a refund of everything left
   */
  public boolean isPaidBackInFull() {
    return paidBackInFull;
  }

  /**
   * Records whether this settled refund left the customer with everything back, decided from the
   * cumulative settled total at settlement time rather than the quote (KAN-256).
   *
   * @param paidBackInFull whether everything is now paid back
   */
  public void recordPaidBackInFull(boolean paidBackInFull) {
    this.paidBackInFull = paidBackInFull;
  }

  /**
   * Why staff gave the money back.
   *
   * @return the reason
   */
  public String getReason() {
    return reason;
  }

  /**
   * Where the refund stands.
   *
   * @return the status
   */
  public RefundStatus getStatus() {
    return status;
  }

  /**
   * The provider's id for the refund.
   *
   * @return the id, or empty before it was sent
   */
  public Optional<String> getExternalId() {
    return Optional.ofNullable(externalId);
  }

  /**
   * Why the provider could not give the money back.
   *
   * @return the reason, or empty unless the refund failed
   */
  public Optional<String> getFailureReason() {
    return Optional.ofNullable(failureReason);
  }

  /**
   * Who asked for the refund.
   *
   * @return the staff member's user id, or empty for a refund made in the Stripe Dashboard or asked
   *     for by a platform operator
   */
  public Optional<UUID> getRequestedBy() {
    return Optional.ofNullable(requestedBy);
  }

  /**
   * The platform operator who asked for the refund from inside the restaurant (KAN-350).
   *
   * @return the operator, or empty when anyone else did
   */
  public Optional<UUID> getRequestedByOperator() {
    return Optional.ofNullable(requestedByOperator);
  }

  /**
   * The paired till that gave cash back.
   *
   * @return the device, or empty for a refund of a card payment
   */
  public Optional<UUID> getDeviceId() {
    return Optional.ofNullable(deviceId);
  }

  /**
   * The drawer session the cash came out of.
   *
   * @return the session, or empty for a refund of a card payment
   */
  public Optional<UUID> getDrawerSessionId() {
    return Optional.ofNullable(drawerSessionId);
  }

  /**
   * Where the refund was made.
   *
   * @return in Dishpatch or in the restaurant's Stripe Dashboard
   */
  public RefundSource getSource() {
    return source;
  }

  /**
   * What Dishpatch returned of its fee for this refund.
   *
   * @return the amount; zero when none
   */
  public Money getFeeReturned() {
    return new Money(feeReturned, Currency.getInstance(currency));
  }

  /**
   * The units an item refund gives back, per order line.
   *
   * @return the units, empty for a full or amount refund
   */
  public Map<UUID, Integer> getUnits() {
    Map<UUID, Integer> units = new LinkedHashMap<>();
    items.forEach(item -> units.put(item.getOrderLineId(), item.getUnits()));
    return units;
  }

  /**
   * What a refund request carries.
   *
   * @param amount what goes back
   * @param units the units per order line for an item refund; empty otherwise
   * @param paidBackInFull whether the customer then has everything back
   * @param reason why, in words for the record
   * @param requestedBy who asked
   * @param byOperator whether they are a platform operator working inside the restaurant
   */
  public record Request(
      Money amount,
      Map<UUID, Integer> units,
      boolean paidBackInFull,
      String reason,
      UUID requestedBy,
      boolean byOperator) {

    /**
     * A request by one of the restaurant's own users.
     *
     * @param amount what goes back
     * @param units the units per order line for an item refund; empty otherwise
     * @param paidBackInFull whether the customer then has everything back
     * @param reason why, in words for the record
     * @param requestedBy who asked
     */
    public Request(
        Money amount,
        Map<UUID, Integer> units,
        boolean paidBackInFull,
        String reason,
        UUID requestedBy) {
      this(amount, units, paidBackInFull, reason, requestedBy, false);
    }

    /** Checks the values are present and copies the units. */
    public Request {
      Objects.requireNonNull(amount, "amount");
      units = Map.copyOf(units);
      Objects.requireNonNull(reason, "reason");
      Objects.requireNonNull(requestedBy, "requestedBy");
    }
  }
}
