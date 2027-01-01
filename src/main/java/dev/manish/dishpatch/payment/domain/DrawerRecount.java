package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A count of a drawer that no longer stands, because the drawer was opened again after it
 * (KAN-498): what was counted and by whom, and who opened the drawer again and why.
 */
@Entity
@Table(name = "drawer_recounts")
public class DrawerRecount extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID drawerSessionId;

  @Column(nullable = false, updatable = false)
  private BigDecimal counted;

  @Column(nullable = false, updatable = false)
  private BigDecimal expected;

  @Column(nullable = false, updatable = false)
  private Instant closedAt;

  @Column(nullable = false, updatable = false)
  private UUID closedBy;

  @Column(updatable = false)
  private UUID closeApprovedBy;

  @Column(nullable = false, updatable = false)
  private Instant reopenedAt;

  @Column(nullable = false, updatable = false)
  private UUID reopenedBy;

  @Column(updatable = false)
  private UUID reopenApprovedBy;

  @Column(nullable = false, updatable = false)
  private String reason;

  /** For Hibernate. */
  protected DrawerRecount() {}

  /**
   * Keeps the count of a closed session.
   *
   * @param session the closed session
   * @param reopening who opens it again
   */
  DrawerRecount(DrawerSession session, Reopening reopening) {
    this.drawerSessionId = session.getId();
    this.counted = session.getCounted().orElseThrow().amount();
    this.expected = session.getExpected().orElseThrow().amount();
    this.closedAt = session.getClosedAt().orElseThrow();
    this.closedBy = session.getClosedBy().orElseThrow();
    this.closeApprovedBy = session.getCloseApprovedBy().orElse(null);
    this.reopenedAt = Objects.requireNonNull(reopening.at(), "at");
    this.reopenedBy = Objects.requireNonNull(reopening.by(), "by");
    this.reopenApprovedBy = reopening.approvedBy().orElse(null);
    this.reason = reopening.reason().strip();
  }

  /**
   * What was counted.
   *
   * @return the amount, in the session's currency
   */
  public BigDecimal getCounted() {
    return counted;
  }

  /**
   * What should have been there.
   *
   * @return the amount, in the session's currency
   */
  public BigDecimal getExpected() {
    return expected;
  }

  /**
   * When it was counted.
   *
   * @return the time
   */
  public Instant getClosedAt() {
    return closedAt;
  }

  /**
   * Who counted it.
   *
   * @return the staff member's user id
   */
  public UUID getClosedBy() {
    return closedBy;
  }

  /**
   * Who approved closing it then.
   *
   * @return the manager or owner, or empty when none had to
   */
  public Optional<UUID> getCloseApprovedBy() {
    return Optional.ofNullable(closeApprovedBy);
  }

  /**
   * Who opened the drawer again.
   *
   * @return the person, when, and why
   */
  public Reopening getReopening() {
    return new Reopening(reopenedAt, reopenedBy, Optional.ofNullable(reopenApprovedBy), reason);
  }

  /**
   * Opening a closed drawer again.
   *
   * @param at when
   * @param by the staff member at the till
   * @param approvedBy the manager or owner who approved it, or empty when one did it
   * @param reason why
   */
  public record Reopening(Instant at, UUID by, Optional<UUID> approvedBy, String reason) {}
}
