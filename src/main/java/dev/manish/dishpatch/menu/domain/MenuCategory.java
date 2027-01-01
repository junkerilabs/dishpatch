package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.menu.KitchenColor;
import dev.manish.dishpatch.menu.KitchenIcon;
import dev.manish.dishpatch.menu.KitchenMark;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A menu category, brand-wide (shown at every location, BR-010) or belonging to one location.
 *
 * <p>Archiving keeps the row, so past orders keep their reference, and frees its sort position.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "menu_categories")
public class MenuCategory extends TenantOwnedEntity {

  private static final int NAME_MAX = 100;
  private static final int DESCRIPTION_MAX = 500;

  private UUID locationId;

  @Column(nullable = false)
  private String name;

  private String description;

  private Integer sortOrder;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private OfferedFor offeredFor = OfferedFor.EVERYDAY;

  @Enumerated(EnumType.STRING)
  private KitchenIcon kitchenIcon;

  @Enumerated(EnumType.STRING)
  private KitchenColor kitchenColor;

  @Column(nullable = false)
  private boolean kitchenSlow;

  private Instant archivedAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected MenuCategory() {}

  /**
   * The checked parts of a new category.
   *
   * @param locationId the location, or null for brand-wide
   * @param name the name
   * @param description the description; blank for none
   * @param sortOrder the position
   */
  private MenuCategory(UUID locationId, String name, String description, int sortOrder) {
    this.locationId = locationId;
    this.name = MenuRules.name(name, NAME_MAX);
    this.description = MenuRules.optionalText(description, DESCRIPTION_MAX);
    this.sortOrder = MenuRules.sortOrder(sortOrder);
  }

  /**
   * A category shown at every location of the brand.
   *
   * @param name the name, 1 to 100 characters
   * @param description the description, up to 500 characters; blank for none
   * @param sortOrder its position among the brand-wide categories
   * @return the category
   */
  public static MenuCategory brandWide(String name, String description, int sortOrder) {
    return new MenuCategory(null, name, description, sortOrder);
  }

  /**
   * A category shown only at one location.
   *
   * @param locationId the location
   * @param name the name, 1 to 100 characters
   * @param description the description, up to 500 characters; blank for none
   * @param sortOrder its position among the location's own categories
   * @return the category
   */
  public static MenuCategory forLocation(
      UUID locationId, String name, String description, int sortOrder) {
    return new MenuCategory(
        Objects.requireNonNull(locationId, "locationId"), name, description, sortOrder);
  }

  /**
   * Changes the name and description.
   *
   * @param name the name, 1 to 100 characters
   * @param description the description, up to 500 characters; blank for none
   */
  public void rename(String name, String description) {
    this.name = MenuRules.name(name, NAME_MAX);
    this.description = MenuRules.optionalText(description, DESCRIPTION_MAX);
  }

  /**
   * Chooses the menus the category's items are on, unless an item chooses its own (KAN-302).
   *
   * @param offeredFor the menus
   */
  public void offerFor(OfferedFor offeredFor) {
    this.offeredFor = Objects.requireNonNull(offeredFor, "offeredFor");
  }

  /**
   * Chooses how the category's dishes show on the kitchen's tickets.
   *
   * @param mark the icon and color, and whether they take longer, for every dish that does not
   *     choose its own
   */
  public void markForKitchen(KitchenMark mark) {
    this.kitchenIcon = mark.icon().orElse(null);
    this.kitchenColor = mark.color().orElse(null);
    this.kitchenSlow = mark.isSlow();
  }

  /**
   * Moves the category to another position. A reorder that swaps positions runs in one transaction;
   * the database checks that positions are unique when it commits.
   *
   * @param sortOrder the new position
   * @throws IllegalStateException if the category is archived
   */
  public void moveTo(int sortOrder) {
    if (isArchived()) {
      throw new IllegalStateException("An archived category has no position");
    }
    this.sortOrder = MenuRules.sortOrder(sortOrder);
  }

  /**
   * Archives the category and frees its position.
   *
   * @param now the time of archiving
   */
  public void archive(Instant now) {
    this.archivedAt = Objects.requireNonNull(now, "now");
    this.sortOrder = null;
  }

  /**
   * Brings an archived category back at a position.
   *
   * @param sortOrder the position it comes back at
   */
  public void restore(int sortOrder) {
    this.sortOrder = MenuRules.sortOrder(sortOrder);
    this.archivedAt = null;
  }

  /**
   * The location the category belongs to.
   *
   * @return the location, or empty for a brand-wide category
   */
  public Optional<UUID> getLocationId() {
    return Optional.ofNullable(locationId);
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
   * The description.
   *
   * @return the description, or empty when there is none
   */
  public Optional<String> getDescription() {
    return Optional.ofNullable(description);
  }

  /**
   * The position.
   *
   * @return the position, or empty when the category is archived
   */
  public Optional<Integer> getSortOrder() {
    return Optional.ofNullable(sortOrder);
  }

  /**
   * The menus the category's items are on.
   *
   * @return the menus
   */
  public OfferedFor getOfferedFor() {
    return offeredFor;
  }

  /**
   * How the category's dishes show on the kitchen's tickets.
   *
   * @return what it chose; the icon and the color can be empty
   */
  public KitchenMark getKitchenMark() {
    return KitchenMark.of(kitchenIcon, kitchenColor, kitchenSlow);
  }

  /**
   * Whether the category is archived.
   *
   * @return true when archived
   */
  public boolean isArchived() {
    return archivedAt != null;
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
