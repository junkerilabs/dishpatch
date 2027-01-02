package dev.manish.dishpatch.coupon.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.UUID;

/**
 * One location, dish or category that an {@link AutomaticDiscount} names. Created and removed only
 * through it.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "automatic_discount_targets")
public class AutomaticDiscountTarget extends TenantOwnedEntity {

  // Written for the join column only; the discount reaches its targets, never the other way round.
  @SuppressWarnings("UnusedVariable")
  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "discount_id", nullable = false, updatable = false)
  private AutomaticDiscount discount;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private Kind kind;

  @Column(updatable = false)
  private UUID locationId;

  @Column(updatable = false)
  private UUID itemId;

  @Column(updatable = false)
  private UUID categoryId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected AutomaticDiscountTarget() {}

  AutomaticDiscountTarget(AutomaticDiscount discount, Kind kind, UUID target) {
    this.discount = discount;
    this.kind = kind;
    this.locationId = kind == Kind.LOCATION ? target : null;
    this.itemId = kind == Kind.ITEM || kind == Kind.GET_ITEM ? target : null;
    this.categoryId = kind == Kind.CATEGORY || kind == Kind.GET_CATEGORY ? target : null;
  }

  Kind getKind() {
    return kind;
  }

  UUID target() {
    return switch (kind) {
      case LOCATION -> locationId;
      case ITEM, GET_ITEM -> itemId;
      case CATEGORY, GET_CATEGORY -> categoryId;
    };
  }

  /** What a discount names it for. */
  enum Kind {
    /** Where it runs. */
    LOCATION,
    /** A dish that is cheaper, or that is bought for another one to be cheaper. */
    ITEM,
    /** A category of such dishes. */
    CATEGORY,
    /** A dish that is cheaper once others are bought. */
    GET_ITEM,
    /** A category of such dishes. */
    GET_CATEGORY
  }
}
