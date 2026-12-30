package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.payment.DrawerMovementKind;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Cash put in a till's drawer or taken out without a sale, or the drawer opened for neither. */
@Entity
@Table(name = "drawer_movements")
public class DrawerMovement extends TenantOwnedEntity {

  /** The longest reason. */
  public static final int MAX_REASON = 200;

  @Column(nullable = false, updatable = false)
  private UUID drawerSessionId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private DrawerMovementKind kind;

  @Column(nullable = false, updatable = false)
  private BigDecimal amount;

  @Column(nullable = false, updatable = false)
  private String reason;

  @Column(nullable = false, updatable = false)
  private UUID madeBy;

  @Column(updatable = false)
  private UUID approvedBy;

  /** For Hibernate. */
  protected DrawerMovement() {}

  /**
   * Records a movement.
   *
   * @param drawerSessionId the open session
   * @param kind in, out or neither
   * @param amount how much; zero for neither
   * @param reason why; surrounding spaces are dropped
   * @param madeBy the staff member
   * @param approvedBy the manager or owner who approved it, or null when none had to
   */
  public DrawerMovement(
      UUID drawerSessionId,
      DrawerMovementKind kind,
      BigDecimal amount,
      String reason,
      UUID madeBy,
      UUID approvedBy) {
    this.drawerSessionId = Objects.requireNonNull(drawerSessionId, "drawerSessionId");
    this.kind = Objects.requireNonNull(kind, "kind");
    if (amount.signum() != (kind == DrawerMovementKind.NO_SALE ? 0 : 1)) {
      throw new IllegalArgumentException("Cash moves exactly when the kind says so");
    }
    this.amount = amount;
    this.reason = reason.strip();
    this.madeBy = Objects.requireNonNull(madeBy, "madeBy");
    this.approvedBy = approvedBy;
  }

  /**
   * In, out or neither.
   *
   * @return the kind
   */
  public DrawerMovementKind getKind() {
    return kind;
  }

  /**
   * How much moved.
   *
   * @return the amount, in the session's currency
   */
  public BigDecimal getAmount() {
    return amount;
  }

  /**
   * Why.
   *
   * @return the reason staff gave
   */
  public String getReason() {
    return reason;
  }

  /**
   * Who did it.
   *
   * @return the staff member's user id
   */
  public UUID getMadeBy() {
    return madeBy;
  }

  /**
   * Who approved it.
   *
   * @return the manager or owner, or empty when none had to
   */
  public Optional<UUID> getApprovedBy() {
    return Optional.ofNullable(approvedBy);
  }
}
