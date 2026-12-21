package dev.manish.dishpatch.loyalty.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.UUID;

/**
 * One location a reward is limited to. Created and removed only through {@link LoyaltyReward}.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "loyalty_reward_locations")
public class LoyaltyRewardLocation extends TenantOwnedEntity {

  // Owns the reward_id column for Hibernate; the domain reads locations through the reward.
  @SuppressWarnings("UnusedVariable")
  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "reward_id", nullable = false, updatable = false)
  private LoyaltyReward reward;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected LoyaltyRewardLocation() {}

  /**
   * A location for a reward.
   *
   * @param reward the reward it belongs to
   * @param locationId the location
   */
  LoyaltyRewardLocation(LoyaltyReward reward, UUID locationId) {
    this.reward = reward;
    this.locationId = locationId;
  }

  /**
   * The location the reward is offered at.
   *
   * @return the location's id
   */
  public UUID getLocationId() {
    return locationId;
  }
}
