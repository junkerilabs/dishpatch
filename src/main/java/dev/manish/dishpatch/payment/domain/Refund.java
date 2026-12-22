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
 * A refund staff asked for (KAN-117). It is recorded as pending in the same transaction that checks
 * it against what is left on the order, then sent to the provider by a worker task, and settled
 * from the provider's answer (KAN-118).
 */
@Entity
@Table(name = "refunds")
public class Refund extends TenantOwnedEntity {

  static final int MAX_REASON = 500;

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

  @Column(nullable = false, updatable = false)
  private UUID requestedBy;

  @OneToMany(mappedBy = "refund", cascade = CascadeType.ALL)
  @BatchSize(size = 100)
  private List<RefundItem> items = new ArrayList<>();

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate. */
  protected Refund() {}

  private Refund(Payment payment, RefundKind kind, Request request) {
    this.orderId = payment.getOrderId();
    this.paymentId = Objects.requireNonNull(payment.getId(), "payment id");
    this.locationId = payment.getLocationId();
    this.kind = Objects.requireNonNull(kind, "kind");
    if (!request.amount().isGreaterThan(Money.zero(request.amount().currency()))) {
      throw new IllegalArgumentException("A refund gives back more than nothing");
    }
    this.amount = request.amount().amount();
    this.currency = request.amount().currency().getCurrencyCode();
    this.paidBackInFull = request.paidBackInFull();
    String trimmed = request.reason().strip();
    if (trimmed.isEmpty() || trimmed.length() > MAX_REASON) {
      throw new IllegalArgumentException("A refund needs a reason of at most 500 characters");
    }
    this.reason = trimmed;
    this.requestedBy = Objects.requireNonNull(request.requestedBy(), "requestedBy");
    this.status = RefundStatus.PENDING;
    if (kind == RefundKind.ITEMS && request.units().isEmpty()) {
      throw new IllegalArgumentException("An item refund names its items");
    }
    request.units().forEach((line, units) -> items.add(new RefundItem(this, line, units)));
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
   * @return the staff member's user id
   */
  public UUID getRequestedBy() {
    return requestedBy;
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
   */
  public record Request(
      Money amount,
      Map<UUID, Integer> units,
      boolean paidBackInFull,
      String reason,
      UUID requestedBy) {

    /** Checks the values are present and copies the units. */
    public Request {
      Objects.requireNonNull(amount, "amount");
      units = Map.copyOf(units);
      Objects.requireNonNull(reason, "reason");
      Objects.requireNonNull(requestedBy, "requestedBy");
    }
  }
}
