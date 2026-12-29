package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * That a station makes a whole category, or one item, at its location (KAN-369). An item's own
 * station wins over its category's.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "station_assignments")
public class StationAssignment extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false)
  private UUID stationId;

  @Column(updatable = false)
  private UUID categoryId;

  @Column(updatable = false)
  private UUID itemId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected StationAssignment() {}

  private StationAssignment(UUID locationId, UUID stationId, UUID categoryId, UUID itemId) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.stationId = Objects.requireNonNull(stationId, "stationId");
    this.categoryId = categoryId;
    this.itemId = itemId;
  }

  /**
   * A category made at a station.
   *
   * @param locationId the location
   * @param stationId the station
   * @param categoryId the category
   * @return the assignment
   */
  public static StationAssignment ofCategory(UUID locationId, UUID stationId, UUID categoryId) {
    return new StationAssignment(
        locationId, stationId, Objects.requireNonNull(categoryId, "categoryId"), null);
  }

  /**
   * An item made at a station.
   *
   * @param locationId the location
   * @param stationId the station
   * @param itemId the item
   * @return the assignment
   */
  public static StationAssignment ofItem(UUID locationId, UUID stationId, UUID itemId) {
    return new StationAssignment(
        locationId, stationId, null, Objects.requireNonNull(itemId, "itemId"));
  }

  /**
   * Moves the category or item to another station.
   *
   * @param stationId the station
   */
  public void moveTo(UUID stationId) {
    this.stationId = Objects.requireNonNull(stationId, "stationId");
  }

  /**
   * The station.
   *
   * @return the station id
   */
  public UUID getStationId() {
    return stationId;
  }

  /**
   * The category.
   *
   * @return the category id, or empty when it is about an item
   */
  public Optional<UUID> getCategoryId() {
    return Optional.ofNullable(categoryId);
  }

  /**
   * The item.
   *
   * @return the item id, or empty when it is about a category
   */
  public Optional<UUID> getItemId() {
    return Optional.ofNullable(itemId);
  }
}
