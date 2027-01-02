package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.UUID;

/**
 * An order that a till took without a connection, that was refused when the till sent it, and that
 * someone took off the till's list. No order has its cash, so this says that it was taken. Never
 * changed.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "removed_offline_orders")
public class RemovedOfflineOrder extends TenantOwnedEntity {

  /** The longest reason for the refusal. */
  public static final int MAX_REFUSAL = 200;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private UUID deviceId;

  @Column(nullable = false, updatable = false)
  private UUID tillOrderId;

  @Column(nullable = false, updatable = false)
  private String number;

  @Column(nullable = false, updatable = false)
  private BigDecimal total;

  @Column(nullable = false, updatable = false)
  private BigDecimal cashTaken;

  @Column(nullable = false, updatable = false)
  private String currency;

  @Column(nullable = false, updatable = false)
  private Instant takenAt;

  @Column(nullable = false, updatable = false)
  private String refusal;

  @Column(nullable = false, updatable = false)
  private UUID removedBy;

  @Column(nullable = false, updatable = false)
  private Instant removedAt;

  /** For Hibernate. */
  protected RemovedOfflineOrder() {}

  /**
   * Keeps what a till reports.
   *
   * @param locationId the location
   * @param deviceId the paired till
   * @param currency the location's currency
   * @param report what the till says about the order
   */
  public RemovedOfflineOrder(UUID locationId, UUID deviceId, Currency currency, Report report) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.deviceId = Objects.requireNonNull(deviceId, "deviceId");
    this.currency = currency.getCurrencyCode();
    this.tillOrderId = report.tillOrderId();
    this.number = report.number().strip();
    this.total = report.total();
    this.cashTaken = report.cashTaken();
    this.takenAt = report.takenAt();
    this.refusal = report.refusal().strip();
    this.removedBy = report.removedBy();
    this.removedAt = report.removedAt();
  }

  /**
   * The number the till gave the order.
   *
   * @return the number as the guest was told
   */
  public String getNumber() {
    return number;
  }

  /**
   * What the till showed the guest.
   *
   * @return the total
   */
  public Money getTotal() {
    return new Money(total, Currency.getInstance(currency));
  }

  /**
   * The cash that went into the till for it.
   *
   * @return the amount; zero for none
   */
  public Money getCashTaken() {
    return new Money(cashTaken, Currency.getInstance(currency));
  }

  /**
   * When the till took the order.
   *
   * @return the time
   */
  public Instant getTakenAt() {
    return takenAt;
  }

  /**
   * Why it was not taken in.
   *
   * @return the reason, as the till was told
   */
  public String getRefusal() {
    return refusal;
  }

  /**
   * Who took it off the till's list.
   *
   * @return the staff member
   */
  public UUID getRemovedBy() {
    return removedBy;
  }

  /**
   * What a till says about an order that was taken off its list.
   *
   * @param tillOrderId the till's own id of the order
   * @param number the number the till gave it
   * @param total what the till showed the guest
   * @param cashTaken the cash that went into the till for it
   * @param takenAt when the till took it
   * @param refusal why it was not taken in
   * @param removedBy who took it off the list
   * @param removedAt when
   */
  public record Report(
      UUID tillOrderId,
      String number,
      BigDecimal total,
      BigDecimal cashTaken,
      Instant takenAt,
      String refusal,
      UUID removedBy,
      Instant removedAt) {

    /** Checks the parts are present. */
    public Report {
      Objects.requireNonNull(tillOrderId, "tillOrderId");
      Objects.requireNonNull(number, "number");
      Objects.requireNonNull(total, "total");
      Objects.requireNonNull(cashTaken, "cashTaken");
      Objects.requireNonNull(takenAt, "takenAt");
      Objects.requireNonNull(refusal, "refusal");
      Objects.requireNonNull(removedBy, "removedBy");
      Objects.requireNonNull(removedAt, "removedAt");
    }
  }
}
