package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.menu.ModifierRules;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
import java.util.OptionalInt;
import java.util.UUID;
import org.hibernate.annotations.OptimisticLock;

/**
 * A reusable group of choices, such as "Size" or "Toppings", with how many a customer picks: at
 * least the minimum and at most the maximum, when there is one. Brand-wide or one location's.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "menu_modifier_groups")
public class ModifierGroup extends TenantOwnedEntity {

  private static final int NAME_MAX = 100;
  private static final int CHOICES_MAX = ModifierRules.CHOICES_MAX;

  private UUID locationId;

  @Column(nullable = false)
  private String name;

  @Column(nullable = false)
  private int minChoices;

  private Integer maxChoices;

  @Column(nullable = false)
  private boolean repeatable;

  private Instant archivedAt;

  @OneToMany(mappedBy = "group", cascade = CascadeType.ALL, orphanRemoval = true)
  @OrderBy("sortOrder")
  // Choices have no version of their own, so a change to a choice raises the group's.
  @OptimisticLock(excluded = false)
  private List<ModifierChoice> choices = new ArrayList<>();

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected ModifierGroup() {}

  /**
   * The checked parts of a new group.
   *
   * @param locationId the location, or null for brand-wide
   * @param name the name
   */
  private ModifierGroup(UUID locationId, String name) {
    this.locationId = locationId;
    this.name = MenuRules.name(name, NAME_MAX);
  }

  /**
   * A brand-wide group that customers may skip and pick any number from.
   *
   * @param name the name, 1 to 100 characters
   * @return the group
   */
  public static ModifierGroup brandWide(String name) {
    return new ModifierGroup(null, name);
  }

  /**
   * A group for one location that customers may skip and pick any number from.
   *
   * @param locationId the location
   * @param name the name, 1 to 100 characters
   * @return the group
   */
  public static ModifierGroup forLocation(UUID locationId, String name) {
    return new ModifierGroup(Objects.requireNonNull(locationId, "locationId"), name);
  }

  /**
   * Renames the group.
   *
   * @param name the name, 1 to 100 characters
   */
  public void rename(String name) {
    this.name = MenuRules.name(name, NAME_MAX);
  }

  /**
   * Sets how many choices a customer picks, with no upper limit.
   *
   * @param min the fewest, 0 to 50
   * @throws IllegalArgumentException if the minimum is out of range
   */
  public void limitChoices(int min) {
    if (min < 0 || min > CHOICES_MAX) {
      throw new IllegalArgumentException("The minimum must be from 0 to %d".formatted(CHOICES_MAX));
    }
    this.minChoices = min;
    this.maxChoices = null;
  }

  /**
   * Sets how many choices a customer picks.
   *
   * @param min the fewest, 0 to 50
   * @param max the most, 1 to 50 and at least {@code min}
   * @throws IllegalArgumentException if a limit is out of range or the minimum is above the maximum
   */
  public void limitChoices(int min, int max) {
    if (max < 1 || max > CHOICES_MAX) {
      throw new IllegalArgumentException("The maximum must be from 1 to %d".formatted(CHOICES_MAX));
    }
    if (min > max) {
      throw new IllegalArgumentException("The minimum cannot be above the maximum");
    }
    limitChoices(min);
    this.maxChoices = max;
  }

  /**
   * Sets whether a choice may be picked more than once, such as two portions of cheese (KAN-503).
   * Each time counts toward the group's limits.
   *
   * @param repeatable true when it may
   */
  public void allowRepeats(boolean repeatable) {
    this.repeatable = repeatable;
  }

  /**
   * Adds a choice at the end of the group.
   *
   * @param name the name, 1 to 100 characters
   * @param priceDelta what the choice adds to the item's price, zero or more
   * @return the new choice
   */
  public ModifierChoice addChoice(String name, BigDecimal priceDelta) {
    int next =
        choices.stream()
                .map(ModifierChoice::getSortOrder)
                .flatMap(Optional::stream)
                .mapToInt(Integer::intValue)
                .max()
                .orElse(-1)
            + 1;
    ModifierChoice choice = new ModifierChoice(this, name, priceDelta, next);
    choices.add(choice);
    return choice;
  }

  /**
   * Archives the group. Its choices stay with it.
   *
   * @param now the time of archiving
   */
  public void archive(Instant now) {
    this.archivedAt = Objects.requireNonNull(now, "now");
  }

  /** Brings an archived group back. */
  public void restore() {
    this.archivedAt = null;
  }

  /**
   * The location the group belongs to.
   *
   * @return the location, or empty for a brand-wide group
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
   * The fewest choices a customer picks.
   *
   * @return the minimum
   */
  public int getMinChoices() {
    return minChoices;
  }

  /**
   * The most choices a customer picks.
   *
   * @return the maximum, or empty for no limit
   */
  public OptionalInt getMaxChoices() {
    return maxChoices == null ? OptionalInt.empty() : OptionalInt.of(maxChoices);
  }

  /**
   * Whether a choice may be picked more than once.
   *
   * @return true when it may
   */
  public boolean isRepeatable() {
    return repeatable;
  }

  /**
   * The choices, archived ones included, in order.
   *
   * @return the choices
   */
  public List<ModifierChoice> getChoices() {
    return List.copyOf(choices);
  }

  /**
   * Whether the group is archived.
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

  /**
   * One of the group's choices.
   *
   * @param choiceId the choice
   * @return the choice, or empty when the group has none with that id
   */
  public Optional<ModifierChoice> choice(UUID choiceId) {
    return choices.stream().filter(choice -> choiceId.equals(choice.getId())).findFirst();
  }

  /**
   * How many choices customers can still be offered.
   *
   * @return the number of choices that are not archived
   */
  public int activeChoiceCount() {
    return (int) choices.stream().filter(choice -> !choice.isArchived()).count();
  }
}
