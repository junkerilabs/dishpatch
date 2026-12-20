package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;

/**
 * A location a staff member or manager works at (KAN-77). The row is the whole fact: it is created
 * or deleted, never changed.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "user_locations")
public class UserLocation extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID userId;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected UserLocation() {}

  /**
   * Gives a user a location.
   *
   * @param userId the staff member or manager
   * @param locationId the location
   */
  public UserLocation(UUID userId, UUID locationId) {
    this.userId = Objects.requireNonNull(userId, "userId");
    this.locationId = Objects.requireNonNull(locationId, "locationId");
  }

  /**
   * The staff member or manager.
   *
   * @return the user id
   */
  public UUID getUserId() {
    return userId;
  }

  /**
   * The location.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }
}
