package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.menu.KitchenColor;
import dev.manish.dishpatch.menu.KitchenIcon;
import dev.manish.dishpatch.menu.KitchenMark;
import dev.manish.dishpatch.shared.media.ShownImage;
import dev.manish.dishpatch.shared.media.StoredImage;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.AttributeOverride;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.OptimisticLock;
import org.hibernate.type.SqlTypes;

/**
 * A dish or product on the menu, in one category. A brand-wide item is offered at every location,
 * which may change its price or availability through a {@link MenuItemLocationOverride}; a location
 * item belongs to one location only (product owner, Dec 19).
 *
 * <p>The price is in the currency of the location the item is sold at. Archiving keeps the row, so
 * past orders keep their reference, and frees its sort position.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "menu_items")
public class MenuItem extends TenantOwnedEntity {

  private static final int NAME_MAX = 150;
  private static final int DESCRIPTION_MAX = 1000;
  private static final int TAGS_MAX = 20;
  private static final int TAG_MAX = 50;

  /** The largest quantity one catering order line may ask for. */
  public static final int MAX_CATERING_QUANTITY = 500;

  @Column(nullable = false)
  private UUID categoryId;

  private UUID locationId;

  @Column(nullable = false)
  private String name;

  private String description;

  @Column(nullable = false)
  private BigDecimal price;

  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(nullable = false)
  private List<String> tags = new ArrayList<>();

  @Embedded
  @AttributeOverride(name = "url", column = @Column(name = "image_url"))
  @AttributeOverride(name = "publicId", column = @Column(name = "image_public_id"))
  private ShownImage image = ShownImage.none();

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private Availability availability;

  private Instant soldOutUntil;

  @Enumerated(EnumType.STRING)
  private OfferedFor offeredFor;

  private Integer cateringMinQuantity;

  private Integer cateringMaxQuantity;

  @Enumerated(EnumType.STRING)
  private KitchenIcon kitchenIcon;

  @Enumerated(EnumType.STRING)
  private KitchenColor kitchenColor;

  private Boolean kitchenSlow;

  private Integer sortOrder;

  private Instant archivedAt;

  @OneToMany(mappedBy = "item", cascade = CascadeType.ALL, orphanRemoval = true)
  @OrderBy("sortOrder")
  // The links have no version of their own, so changing them raises the item's.
  @OptimisticLock(excluded = false)
  private List<ItemModifierGroup> modifierGroups = new ArrayList<>();

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected MenuItem() {}

  /**
   * The checked parts of a new item.
   *
   * @param categoryId the category
   * @param locationId the location, or null for brand-wide
   * @param name the name
   * @param description the description; blank for none
   * @param price the price
   * @param sortOrder the position in the category
   */
  private MenuItem(
      UUID categoryId,
      UUID locationId,
      String name,
      String description,
      BigDecimal price,
      int sortOrder) {
    this.categoryId = Objects.requireNonNull(categoryId, "categoryId");
    this.locationId = locationId;
    this.name = MenuRules.name(name, NAME_MAX);
    this.description = MenuRules.optionalText(description, DESCRIPTION_MAX);
    this.price = MenuRules.price(price);
    this.availability = Availability.AVAILABLE;
    this.sortOrder = MenuRules.sortOrder(sortOrder);
  }

  /**
   * An item offered at every location of the brand.
   *
   * @param categoryId its category
   * @param name the name, 1 to 150 characters
   * @param description the description, up to 1000 characters; blank for none
   * @param price the price, zero or more with at most 2 decimals
   * @param sortOrder its position in the category
   * @return the item, available
   */
  public static MenuItem brandWide(
      UUID categoryId, String name, String description, BigDecimal price, int sortOrder) {
    return new MenuItem(categoryId, null, name, description, price, sortOrder);
  }

  /**
   * An item offered only at one location.
   *
   * @param categoryId its category, brand-wide or the same location's
   * @param locationId the location
   * @param name the name, 1 to 150 characters
   * @param description the description, up to 1000 characters; blank for none
   * @param price the price, zero or more with at most 2 decimals
   * @param sortOrder its position in the category
   * @return the item, available
   */
  public static MenuItem forLocation(
      UUID categoryId,
      UUID locationId,
      String name,
      String description,
      BigDecimal price,
      int sortOrder) {
    return new MenuItem(
        categoryId,
        Objects.requireNonNull(locationId, "locationId"),
        name,
        description,
        price,
        sortOrder);
  }

  /**
   * Changes the name and description.
   *
   * @param name the name, 1 to 150 characters
   * @param description the description, up to 1000 characters; blank for none
   */
  public void describe(String name, String description) {
    this.name = MenuRules.name(name, NAME_MAX);
    this.description = MenuRules.optionalText(description, DESCRIPTION_MAX);
  }

  /**
   * Changes the price.
   *
   * @param price the price, zero or more with at most 2 decimals
   */
  public void reprice(BigDecimal price) {
    this.price = MenuRules.price(price);
  }

  /**
   * Replaces the search tags, trimmed and lower-cased by the caller's rules.
   *
   * @param tags up to 20 tags of 1 to 50 characters
   */
  public void tag(List<String> tags) {
    List<String> cleaned = tags.stream().map(tag -> MenuRules.name(tag, TAG_MAX)).toList();
    if (cleaned.size() > TAGS_MAX) {
      throw new IllegalArgumentException("An item can have at most %d tags".formatted(TAGS_MAX));
    }
    this.tags = new ArrayList<>(cleaned);
  }

  /**
   * Sets or clears the image.
   *
   * @param imageUrl an https URL; blank for none, and the address of the uploaded picture it shows
   *     keeps that picture
   * @return the uploaded picture it no longer shows, to delete
   */
  public Optional<String> showImage(String imageUrl) {
    String url = MenuRules.optionalText(imageUrl, 2048);
    if (url != null && !url.startsWith("https://")) {
      throw new IllegalArgumentException("An image URL must use https");
    }
    return show(image().at(url));
  }

  /**
   * Shows an uploaded picture.
   *
   * @param uploaded the checked upload
   * @return the uploaded picture it replaces, to delete
   */
  public Optional<String> showUpload(StoredImage uploaded) {
    return show(ShownImage.of(uploaded));
  }

  private Optional<String> show(ShownImage next) {
    Optional<String> replaced = image().uploadReplacedBy(next);
    this.image = next;
    return replaced;
  }

  /** The picture; Hibernate loads one with no column set as {@code null}. */
  private ShownImage image() {
    return image == null ? ShownImage.none() : image;
  }

  /**
   * Makes the item available or hides it.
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

  /** Marks the item sold out until staff change it. */
  public void soldOut() {
    this.availability = Availability.SOLD_OUT;
    this.soldOutUntil = null;
  }

  /**
   * Marks the item sold out until a time, when it becomes available again by itself.
   *
   * @param until when the item comes back
   */
  public void soldOutUntil(Instant until) {
    this.availability = Availability.SOLD_OUT;
    this.soldOutUntil = Objects.requireNonNull(until, "until");
  }

  /**
   * Chooses the menus the item is on and how many of it a catering order may ask for (KAN-302).
   *
   * @param offeredFor the menus, or null to follow the item's category
   * @param minQuantity the fewest in a catering order, or null for one
   * @param maxQuantity the most in a catering order, or null for {@link #MAX_CATERING_QUANTITY}
   * @throws IllegalArgumentException if a quantity is out of range or the largest is below the
   *     smallest
   */
  public void cater(OfferedFor offeredFor, Integer minQuantity, Integer maxQuantity) {
    int fewest = Objects.requireNonNullElse(minQuantity, 1);
    int most = Objects.requireNonNullElse(maxQuantity, MAX_CATERING_QUANTITY);
    if (fewest < 1 || most < fewest || most > MAX_CATERING_QUANTITY) {
      throw new IllegalArgumentException(
          "A catering order takes 1 to %d of an item".formatted(MAX_CATERING_QUANTITY));
    }
    this.offeredFor = offeredFor;
    this.cateringMinQuantity = minQuantity;
    this.cateringMaxQuantity = maxQuantity;
  }

  /**
   * The availability customers see at a moment: sold out until a time that has passed counts as
   * available.
   *
   * @param now the moment
   * @return the availability
   */
  public Availability availabilityAt(Instant now) {
    if (availability == Availability.SOLD_OUT
        && soldOutUntil != null
        && !now.isBefore(soldOutUntil)) {
      return Availability.AVAILABLE;
    }
    return availability;
  }

  /**
   * Moves the item to another category or position.
   *
   * @param categoryId the category
   * @param sortOrder the position in it
   * @throws IllegalStateException if the item is archived
   */
  public void moveTo(UUID categoryId, int sortOrder) {
    if (isArchived()) {
      throw new IllegalStateException("An archived item has no position");
    }
    this.categoryId = Objects.requireNonNull(categoryId, "categoryId");
    this.sortOrder = MenuRules.sortOrder(sortOrder);
  }

  /**
   * Chooses how the item shows on the kitchen's tickets.
   *
   * @param mark the icon and color, and whether it takes longer; each that is empty follows the
   *     category
   */
  public void markForKitchen(KitchenMark mark) {
    this.kitchenIcon = mark.icon().orElse(null);
    this.kitchenColor = mark.color().orElse(null);
    this.kitchenSlow = mark.slow().orElse(null);
  }

  /**
   * Archives the item and frees its position.
   *
   * @param now the time of archiving
   */
  public void archive(Instant now) {
    this.archivedAt = Objects.requireNonNull(now, "now");
    this.sortOrder = null;
  }

  /**
   * Brings an archived item back at a position in its category.
   *
   * @param sortOrder the position
   */
  public void restore(int sortOrder) {
    this.sortOrder = MenuRules.sortOrder(sortOrder);
    this.archivedAt = null;
  }

  /**
   * Offers modifier groups with the item, in the order given, replacing the earlier list.
   *
   * @param groupIds the groups, each at most once
   */
  public void offerModifierGroups(List<UUID> groupIds) {
    if (groupIds.stream().distinct().count() != groupIds.size()) {
      throw new IllegalArgumentException("A modifier group can be offered once per item");
    }
    // A group that stays keeps its row: Hibernate adds rows before it deletes any, so replacing
    // one with an equal one would break the unique key on item and group.
    modifierGroups.removeIf(link -> !groupIds.contains(link.getGroupId()));
    for (UUID groupId : groupIds) {
      ItemModifierGroup link =
          modifierGroups.stream()
              .filter(kept -> kept.getGroupId().equals(groupId))
              .findFirst()
              .orElseGet(() -> new ItemModifierGroup(this, groupId));
      // Moving each to the end in turn leaves the list in the order given.
      modifierGroups.remove(link);
      modifierGroups.add(link);
    }
    for (int i = 0; i < groupIds.size(); i++) {
      modifierGroups.get(i).moveTo(i);
    }
  }

  /**
   * The menus the item is on.
   *
   * @return the item's own choice, or empty when it follows its category
   */
  public Optional<OfferedFor> getOfferedFor() {
    return Optional.ofNullable(offeredFor);
  }

  /**
   * The fewest of the item in a catering order.
   *
   * @return the quantity, or empty for one
   */
  public Optional<Integer> getCateringMinQuantity() {
    return Optional.ofNullable(cateringMinQuantity);
  }

  /**
   * The most of the item in a catering order.
   *
   * @return the quantity, or empty for {@link #MAX_CATERING_QUANTITY}
   */
  public Optional<Integer> getCateringMaxQuantity() {
    return Optional.ofNullable(cateringMaxQuantity);
  }

  /**
   * The category.
   *
   * @return the category id
   */
  public UUID getCategoryId() {
    return categoryId;
  }

  /**
   * The location the item belongs to.
   *
   * @return the location, or empty for a brand-wide item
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
   * The item's own price, before any location override.
   *
   * @return the price at scale 2
   */
  public BigDecimal getPrice() {
    return price;
  }

  /**
   * The search tags.
   *
   * @return the tags
   */
  public List<String> getTags() {
    return List.copyOf(tags);
  }

  /**
   * The image.
   *
   * @return the image URL, or empty when there is none
   */
  public Optional<String> getImageUrl() {
    return Optional.ofNullable(image().url());
  }

  /**
   * The stored availability, before a sold-out time is applied.
   *
   * @return the availability
   */
  public Availability getAvailability() {
    return availability;
  }

  /**
   * When a sold-out item comes back by itself.
   *
   * @return the time, or empty when there is none
   */
  public Optional<Instant> getSoldOutUntil() {
    return Optional.ofNullable(soldOutUntil);
  }

  /**
   * The position in the category.
   *
   * @return the position, or empty when the item is archived
   */
  public Optional<Integer> getSortOrder() {
    return Optional.ofNullable(sortOrder);
  }

  /**
   * The modifier groups offered with the item, in order.
   *
   * @return the group ids
   */
  public List<UUID> getModifierGroupIds() {
    return modifierGroups.stream().map(ItemModifierGroup::getGroupId).toList();
  }

  /**
   * How the item shows on the kitchen's tickets.
   *
   * @return what it chose for itself; an empty part follows its category
   */
  public KitchenMark getKitchenMark() {
    return KitchenMark.of(kitchenIcon, kitchenColor, kitchenSlow);
  }

  /**
   * Whether the item is archived.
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
