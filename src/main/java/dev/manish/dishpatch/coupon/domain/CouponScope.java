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
 * One limit on a coupon: a location, customer, item or category, in the column that matches its
 * kind. Created and removed only through {@link Coupon}.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "coupon_scopes")
public class CouponScope extends TenantOwnedEntity {

  // Written for the join column only; the coupon reaches its limits, never the other way round.
  @SuppressWarnings("UnusedVariable")
  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "coupon_id", nullable = false, updatable = false)
  private Coupon coupon;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private ScopeKind kind;

  @Column(updatable = false)
  private UUID locationId;

  @Column(updatable = false)
  private UUID customerId;

  @Column(updatable = false)
  private UUID itemId;

  @Column(updatable = false)
  private UUID categoryId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected CouponScope() {}

  /**
   * Limits a coupon to one location, customer, item or category.
   *
   * @param coupon the coupon
   * @param kind what the target is
   * @param target the location, customer, item or category
   */
  CouponScope(Coupon coupon, ScopeKind kind, UUID target) {
    this.coupon = coupon;
    this.kind = kind;
    this.locationId = kind == ScopeKind.LOCATION ? target : null;
    this.customerId = kind == ScopeKind.CUSTOMER ? target : null;
    this.itemId = kind == ScopeKind.ITEM ? target : null;
    this.categoryId = kind == ScopeKind.CATEGORY ? target : null;
  }

  /**
   * What the target is.
   *
   * @return the kind
   */
  public ScopeKind getKind() {
    return kind;
  }

  /**
   * The location, customer, item or category this limit names.
   *
   * @return the target's id
   */
  public UUID target() {
    return switch (kind) {
      case LOCATION -> locationId;
      case CUSTOMER -> customerId;
      case ITEM -> itemId;
      case CATEGORY -> categoryId;
    };
  }
}
