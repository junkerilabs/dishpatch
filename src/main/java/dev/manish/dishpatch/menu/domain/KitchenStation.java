package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A place in a location's kitchen that makes part of its menu, such as the grill (KAN-369). A
 * removed station keeps its row, because the orders it made name it.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "kitchen_stations")
public class KitchenStation extends TenantOwnedEntity {

  /** The longest name. */
  public static final int NAME_MAX = 40;

  /** How a color is written, such as {@code #1f8a4c}. */
  public static final String COLOR = "#[0-9a-f]{6}";

  /** The most that a station starts sooner than the others, in minutes. */
  public static final int EARLY_MAX = 120;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false)
  private String name;

  @Column(nullable = false)
  private String color;

  @Column(nullable = false)
  private int sortOrder;

  @Column(nullable = false)
  private int earlyMinutes;

  private Instant archivedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected KitchenStation() {}

  /**
   * A new station.
   *
   * @param locationId the location
   * @param name the name, 1 to 40 characters
   * @param color the color, such as {@code #1f8a4c}
   * @param sortOrder its position
   */
  public KitchenStation(UUID locationId, String name, String color, int sortOrder) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.name = MenuRules.name(name, NAME_MAX);
    this.color = checked(color);
    this.sortOrder = MenuRules.sortOrder(sortOrder);
  }

  /**
   * Changes how the station shows.
   *
   * @param name the name, 1 to 40 characters
   * @param color the color, such as {@code #1f8a4c}
   * @param sortOrder its position
   */
  public void change(String name, String color, int sortOrder) {
    this.name = MenuRules.name(name, NAME_MAX);
    this.color = checked(color);
    this.sortOrder = MenuRules.sortOrder(sortOrder);
  }

  /**
   * Chooses how much sooner the station starts an order for later with a dish that takes longer.
   *
   * @param minutes the minutes, from 0 for no sooner than the others
   */
  public void startEarly(int minutes) {
    if (minutes < 0 || minutes > EARLY_MAX) {
      throw new IllegalArgumentException("A station starts at most 120 minutes sooner");
    }
    this.earlyMinutes = minutes;
  }

  private static String checked(String color) {
    if (!color.matches(COLOR)) {
      throw new IllegalArgumentException("A color is written as #1f8a4c");
    }
    return color;
  }

  /**
   * Removes the station from the kitchen.
   *
   * @param now the time
   */
  public void archive(Instant now) {
    this.archivedAt = Objects.requireNonNull(now, "now");
  }

  /**
   * The name.
   *
   * @return the name
   */
  public String getName() {
    return name;
  }

  /**
   * The color.
   *
   * @return the color, such as {@code #1f8a4c}
   */
  public String getColor() {
    return color;
  }

  /**
   * The position among the location's stations.
   *
   * @return the position, from 0
   */
  public int getSortOrder() {
    return sortOrder;
  }

  /**
   * How much sooner it starts an order for later with a dish that takes longer.
   *
   * @return the minutes, 0 for no sooner than the others
   */
  public int getEarlyMinutes() {
    return earlyMinutes;
  }

  /**
   * Whether the station was removed.
   *
   * @return true when it was
   */
  public boolean isArchived() {
    return archivedAt != null;
  }
}
