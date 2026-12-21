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
 * One location the loyalty program runs at. Created and removed only through {@link
 * LoyaltySettings}.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "loyalty_settings_locations")
public class LoyaltySettingsLocation extends TenantOwnedEntity {

  // Owns the settings_id column for Hibernate; the domain reads locations through the settings.
  @SuppressWarnings("UnusedVariable")
  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "settings_id", nullable = false, updatable = false)
  private LoyaltySettings settings;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected LoyaltySettingsLocation() {}

  /**
   * A location for the program's settings.
   *
   * @param settings the settings it belongs to
   * @param locationId the location
   */
  LoyaltySettingsLocation(LoyaltySettings settings, UUID locationId) {
    this.settings = settings;
    this.locationId = locationId;
  }

  /**
   * The location the program runs at.
   *
   * @return the location's id
   */
  public UUID getLocationId() {
    return locationId;
  }
}
