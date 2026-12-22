package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;

/** The units of one order line that an item refund gives back. */
@Entity
@Table(name = "refund_items")
public class RefundItem extends TenantOwnedEntity {

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "refund_id", nullable = false, updatable = false)
  private Refund refund;

  @Column(name = "order_item_id", nullable = false, updatable = false)
  private UUID orderLineId;

  @Column(nullable = false, updatable = false)
  private int units;

  /** For Hibernate. */
  protected RefundItem() {}

  RefundItem(Refund refund, UUID orderLineId, int units) {
    if (units <= 0) {
      throw new IllegalArgumentException("A refund item gives back at least one unit");
    }
    this.refund = Objects.requireNonNull(refund, "refund");
    this.orderLineId = Objects.requireNonNull(orderLineId, "orderLineId");
    this.units = units;
  }

  /**
   * The refund this item belongs to.
   *
   * @return the refund's id
   */
  public UUID getRefundId() {
    return refund.getId();
  }

  /**
   * The order line.
   *
   * @return its id
   */
  public UUID getOrderLineId() {
    return orderLineId;
  }

  /**
   * How many units go back.
   *
   * @return the units
   */
  public int getUnits() {
    return units;
  }
}
