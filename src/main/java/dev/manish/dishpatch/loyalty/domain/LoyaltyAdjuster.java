package dev.manish.dishpatch.loyalty.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;

/**
 * A member of staff who adjusts points (KAN-261). The row holds nothing but the staff member: it is
 * locked while each of their adjustments is checked against their daily total and counted for the
 * volume alert, so two adjustments at once are checked one after the other.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "loyalty_adjusters")
public class LoyaltyAdjuster extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID staffId;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected LoyaltyAdjuster() {}

  private LoyaltyAdjuster(UUID staffId) {
    this.staffId = Objects.requireNonNull(staffId);
  }

  /**
   * The row for a member of staff's first adjustment.
   *
   * @param staffId the member of staff
   * @return the row, not yet saved
   */
  public static LoyaltyAdjuster of(UUID staffId) {
    return new LoyaltyAdjuster(staffId);
  }

  /**
   * The member of staff.
   *
   * @return their user id
   */
  public UUID getStaffId() {
    return staffId;
  }
}
