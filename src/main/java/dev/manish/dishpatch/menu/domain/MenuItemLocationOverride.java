package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A location's own price or availability for a brand-wide item, so a chain keeps one item and each
 * location changes only what differs. A value that is not set falls back to the item's own.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "menu_item_location_overrides")
public class MenuItemLocationOverride extends TenantOwnedEntity {

  @Column(nullable = false)
  private UUID itemId;

  @Column(nullable = false)
  private UUID locationId;

  private BigDecimal price;

  @Enumerated(EnumType.STRING)
  private Availability availability;

  private Instant soldOutUntil;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected MenuItemLocationOverride() {}

  /**
   * An override that changes nothing yet.
   *
   * @param item the brand-wide item
   * @param locationId the location
   * @throws IllegalArgumentException if the item belongs to one location
   */
  public MenuItemLocationOverride(MenuItem item, UUID locationId) {
    if (item.getLocationId().isPresent()) {
      throw new IllegalArgumentException("Only a brand-wide item has location overrides");
    }
    this.itemId = Objects.requireNonNull(item.getId(), "item must be saved first");
    this.locationId = Objects.requireNonNull(locationId, "locationId");
  }

  /**
   * Sets the location's price.
   *
   * @param price the price, zero or more with at most 2 decimals
   */
  public void reprice(BigDecimal price) {
    this.price = MenuRules.price(price);
  }

  /** Goes back to the item's own price. */
  public void clearPrice() {
    this.price = null;
  }

  /**
   * Makes the item available or hides it at the location.
   *
   * @param availability {@link Availability#AVAILABLE} or {@link Availability#HIDDEN}; sold out has
   *     {@link #soldOut}
   */
  public void makeAvailable(Availability availability) {
    if (availability == Availability.SOLD_OUT) {
      throw new IllegalArgumentException("Use soldOut to mark an item sold out");
    }
    this.availability = Objects.requireNonNull(availability, "availability");
    this.soldOutUntil = null;
  }

  /** Marks the item sold out at the location until staff change it. */
  public void soldOut() {
    this.availability = Availability.SOLD_OUT;
    this.soldOutUntil = null;
  }

  /**
   * Marks the item sold out at the location until a time.
   *
   * @param until when the item comes back
   */
  public void soldOutUntil(Instant until) {
    this.availability = Availability.SOLD_OUT;
    this.soldOutUntil = Objects.requireNonNull(until, "until");
  }

  /** Goes back to the item's own availability. */
  public void clearAvailability() {
    this.availability = null;
    this.soldOutUntil = null;
  }

  /**
   * The item.
   *
   * @return the item id
   */
  public UUID getItemId() {
    return itemId;
  }

  /**
   * The location.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * The location's price.
   *
   * @return the price, or empty to use the item's own
   */
  public Optional<BigDecimal> getPrice() {
    return Optional.ofNullable(price);
  }

  /**
   * The location's availability.
   *
   * @return the availability, or empty to use the item's own
   */
  public Optional<Availability> getAvailability() {
    return Optional.ofNullable(availability);
  }

  /**
   * When the item comes back by itself at the location.
   *
   * @return the time, or empty when there is none
   */
  public Optional<Instant> getSoldOutUntil() {
    return Optional.ofNullable(soldOutUntil);
  }

  /**
   * The location's availability at a moment: sold out until a time that has passed counts as
   * available, as {@link MenuItem#availabilityAt(Instant)} does for the item itself.
   *
   * @param now the moment
   * @return the availability, or empty to use the item's own
   */
  public Optional<Availability> availabilityAt(Instant now) {
    if (availability == Availability.SOLD_OUT
        && soldOutUntil != null
        && !now.isBefore(soldOutUntil)) {
      return Optional.of(Availability.AVAILABLE);
    }
    return Optional.ofNullable(availability);
  }

  /**
   * The version that {@code If-Match} checks.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }
}
