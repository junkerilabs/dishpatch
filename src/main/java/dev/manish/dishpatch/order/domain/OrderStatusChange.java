package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One entry in an order's status history, written in the same transaction as the change (KAN-98).
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "order_status_history")
public class OrderStatusChange extends TenantOwnedEntity {

  @Column(nullable = false)
  private UUID orderId;

  @Enumerated(EnumType.STRING)
  private OrderStatus fromStatus;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private OrderStatus toStatus;

  private UUID changedBy;

  private UUID changedByOperator;

  // The manager or owner who allowed a staff member to do it.
  private UUID approvedBy;

  private String reason;

  @Column(nullable = false)
  private Instant changedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected OrderStatusChange() {}

  /**
   * The checked parts of an entry.
   *
   * @param orderId the order
   * @param fromStatus the status before, or null when the order was placed
   * @param toStatus the status after
   * @param changedBy who made the change, or null for the system
   * @param reason why, or null
   * @param changedAt when
   */
  private OrderStatusChange(
      UUID orderId,
      OrderStatus fromStatus,
      OrderStatus toStatus,
      UUID changedBy,
      String reason,
      Instant changedAt) {
    this.orderId = Objects.requireNonNull(orderId, "orderId");
    this.fromStatus = fromStatus;
    this.toStatus = Objects.requireNonNull(toStatus, "toStatus");
    this.changedBy = changedBy;
    this.reason = reason;
    this.changedAt = Objects.requireNonNull(changedAt, "changedAt");
  }

  /**
   * The first entry, when the order is placed.
   *
   * @param orderId the order
   * @param placedAt when it was placed
   * @return the entry
   */
  public static OrderStatusChange placed(UUID orderId, Instant placedAt) {
    return new OrderStatusChange(orderId, null, OrderStatus.PENDING, null, null, placedAt);
  }

  /**
   * A change made by a person.
   *
   * @param orderId the order
   * @param from the status before
   * @param to the status after
   * @param userId who changed it
   * @param reason why, such as a cancellation reason; blank for none
   * @param at when
   * @return the entry
   */
  public static OrderStatusChange byUser(
      UUID orderId, OrderStatus from, OrderStatus to, UUID userId, String reason, Instant at) {
    return new OrderStatusChange(
        orderId,
        Objects.requireNonNull(from, "from"),
        to,
        Objects.requireNonNull(userId, "userId"),
        reason.isBlank() ? null : reason.strip(),
        at);
  }

  /**
   * A change made by a platform operator working inside the restaurant (KAN-350).
   *
   * @param orderId the order
   * @param from the status before
   * @param to the status after
   * @param operatorId who changed it
   * @param reason why, such as a cancellation reason; blank for none
   * @param at when
   * @return the entry
   */
  public static OrderStatusChange byOperator(
      UUID orderId, OrderStatus from, OrderStatus to, UUID operatorId, String reason, Instant at) {
    OrderStatusChange change =
        new OrderStatusChange(
            orderId,
            Objects.requireNonNull(from, "from"),
            to,
            null,
            reason.isBlank() ? null : reason.strip(),
            at);
    change.changedByOperator = Objects.requireNonNull(operatorId, "operatorId");
    return change;
  }

  /**
   * Keeps who allowed the change. Call it before saving.
   *
   * @param approver the manager or owner who approved it, or empty when nobody had to
   * @return this entry
   */
  public OrderStatusChange approvedBy(Optional<UUID> approver) {
    approvedBy = approver.orElse(null);
    return this;
  }

  /**
   * The manager or owner who allowed a staff member to make the change.
   *
   * @return their id, or empty when nobody had to
   */
  public Optional<UUID> getApprovedBy() {
    return Optional.ofNullable(approvedBy);
  }

  /**
   * A change made by the system, such as the abandoned order job.
   *
   * @param orderId the order
   * @param from the status before
   * @param to the status after
   * @param reason why
   * @param at when
   * @return the entry
   */
  public static OrderStatusChange bySystem(
      UUID orderId, OrderStatus from, OrderStatus to, String reason, Instant at) {
    return new OrderStatusChange(
        orderId, Objects.requireNonNull(from, "from"), to, null, reason.strip(), at);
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
   * The status before.
   *
   * @return the status, or empty for the entry made when the order was placed
   */
  public Optional<OrderStatus> getFromStatus() {
    return Optional.ofNullable(fromStatus);
  }

  /**
   * The status after.
   *
   * @return the status
   */
  public OrderStatus getToStatus() {
    return toStatus;
  }

  /**
   * Who made the change.
   *
   * @return the user, or empty when the system or a platform operator made it
   */
  public Optional<UUID> getChangedBy() {
    return Optional.ofNullable(changedBy);
  }

  /**
   * The platform operator who made the change from inside the restaurant.
   *
   * @return the operator, or empty when anyone else made it
   */
  public Optional<UUID> getChangedByOperator() {
    return Optional.ofNullable(changedByOperator);
  }

  /**
   * Why the status changed.
   *
   * @return the reason, or empty when none was given
   */
  public Optional<String> getReason() {
    return Optional.ofNullable(reason);
  }

  /**
   * When the status changed.
   *
   * @return the time
   */
  public Instant getChangedAt() {
    return changedAt;
  }
}
