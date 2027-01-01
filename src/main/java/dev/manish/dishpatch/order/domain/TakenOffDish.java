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
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A dish that came off an order after the kitchen got it (KAN-508): what it was, who took it off,
 * who agreed and why. Never changed.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "taken_off_dishes")
public class TakenOffDish extends TenantOwnedEntity {

  /** The longest reason. */
  public static final int MAX_REASON = 200;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private UUID orderId;

  @Column(nullable = false, updatable = false)
  private String orderNumber;

  @Column(nullable = false, updatable = false)
  private String dish;

  @Column(nullable = false, updatable = false)
  private int quantity;

  @Column(nullable = false, updatable = false)
  private BigDecimal amount;

  @Column(nullable = false, updatable = false)
  private String currency;

  @Column(updatable = false)
  private UUID takenOffBy;

  @Column(updatable = false)
  private UUID approvedBy;

  @Column(nullable = false, updatable = false)
  private String reason;

  @Column(nullable = false, updatable = false)
  private Instant takenOffAt;

  /** For Hibernate. */
  protected TakenOffDish() {}

  /**
   * Keeps what came off.
   *
   * @param order the order
   * @param dish the dish's name
   * @param quantity how many came off
   * @param amount what they cost on the order
   * @param why who took it off, who agreed and why
   */
  public TakenOffDish(Order order, String dish, int quantity, Money amount, Why why) {
    this.locationId = order.getLocationId();
    this.orderId = order.getId();
    this.orderNumber = order.getOrderNumber();
    this.dish = Objects.requireNonNull(dish, "dish");
    this.quantity = quantity;
    this.amount = amount.amount();
    this.currency = amount.currency().getCurrencyCode();
    this.takenOffBy = why.by();
    this.approvedBy = why.approvedBy();
    this.reason = why.reason().strip();
    this.takenOffAt = Objects.requireNonNull(why.at(), "at");
  }

  /**
   * The order's number.
   *
   * @return the number as people read it
   */
  public String getOrderNumber() {
    return orderNumber;
  }

  /**
   * The dish.
   *
   * @return its name on the order
   */
  public String getDish() {
    return dish;
  }

  /**
   * How many came off.
   *
   * @return the number
   */
  public int getQuantity() {
    return quantity;
  }

  /**
   * What they cost on the order, before discounts and tax.
   *
   * @return the amount
   */
  public Money getAmount() {
    return new Money(amount, Currency.getInstance(currency));
  }

  /**
   * Who took it off.
   *
   * @return the staff member, or empty for a platform operator
   */
  public Optional<UUID> getTakenOffBy() {
    return Optional.ofNullable(takenOffBy);
  }

  /**
   * Who agreed.
   *
   * @return the manager or owner, or empty when nobody had to
   */
  public Optional<UUID> getApprovedBy() {
    return Optional.ofNullable(approvedBy);
  }

  /**
   * Why it came off.
   *
   * @return the reason
   */
  public String getReason() {
    return reason;
  }

  /**
   * When it came off.
   *
   * @return the time
   */
  public Instant getTakenOffAt() {
    return takenOffAt;
  }

  /**
   * What goes with everything one change took off.
   *
   * @param by the staff member, or null for a platform operator
   * @param approvedBy the manager who agreed, or null when nobody had to
   * @param reason why
   * @param at when
   */
  public record Why(@Nullable UUID by, @Nullable UUID approvedBy, String reason, Instant at) {}
}
