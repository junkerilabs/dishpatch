package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.menu.SpiceLevel;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * One choice in a modifier group, such as "Large" or "Extra cheese", and what it adds to the item's
 * price. Created through {@link ModifierGroup#addChoice}; changes to it raise the group's version.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "menu_modifier_choices")
public class ModifierChoice extends TenantOwnedEntity {

  private static final int NAME_MAX = 100;

  // Written for the join column only; the group reaches its choices, never the other way round.
  @SuppressWarnings("UnusedVariable")
  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "group_id", nullable = false, updatable = false)
  private ModifierGroup group;

  @Column(nullable = false)
  private String name;

  @Column(nullable = false)
  private BigDecimal priceDelta;

  @Column(nullable = false)
  private boolean available;

  @Column(nullable = false)
  private short spiceLevel;

  private Integer sortOrder;

  private Instant archivedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected ModifierChoice() {}

  /**
   * A new available choice.
   *
   * @param group its group
   * @param name the name, 1 to 100 characters
   * @param priceDelta what it adds to the item's price, zero or more
   * @param sortOrder its position in the group
   */
  ModifierChoice(ModifierGroup group, String name, BigDecimal priceDelta, int sortOrder) {
    this.group = group;
    this.name = MenuRules.name(name, NAME_MAX);
    this.priceDelta = MenuRules.price(priceDelta);
    this.available = true;
    this.sortOrder = MenuRules.sortOrder(sortOrder);
  }

  /**
   * Changes the name and price.
   *
   * @param name the name, 1 to 100 characters
   * @param priceDelta what it adds to the item's price, zero or more
   */
  public void change(String name, BigDecimal priceDelta) {
    this.name = MenuRules.name(name, NAME_MAX);
    this.priceDelta = MenuRules.price(priceDelta);
  }

  /**
   * Makes the choice available or unavailable.
   *
   * @param available whether customers can pick it
   */
  public void makeAvailable(boolean available) {
    this.available = available;
  }

  /**
   * Sets how spicy the kitchen's tickets show it to be.
   *
   * @param level the chilis, 0 to 3
   */
  public void spice(int level) {
    if (level < 0 || level > SpiceLevel.MAX) {
      throw new IllegalArgumentException("A choice has 0 to %d chilis".formatted(SpiceLevel.MAX));
    }
    this.spiceLevel = (short) level;
  }

  /**
   * Archives the choice and frees its position.
   *
   * @param now the time of archiving
   */
  public void archive(Instant now) {
    this.archivedAt = Objects.requireNonNull(now, "now");
    this.sortOrder = null;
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
   * What the choice adds to the item's price.
   *
   * @return the price delta at scale 2
   */
  public BigDecimal getPriceDelta() {
    return priceDelta;
  }

  /**
   * Whether customers can pick it.
   *
   * @return true when available
   */
  public boolean isAvailable() {
    return available;
  }

  /**
   * How spicy it is.
   *
   * @return the chilis, 0 to 3
   */
  public int getSpiceLevel() {
    return spiceLevel;
  }

  /**
   * The position in the group.
   *
   * @return the position, or empty when the choice is archived
   */
  public Optional<Integer> getSortOrder() {
    return Optional.ofNullable(sortOrder);
  }

  /**
   * Whether the choice is archived.
   *
   * @return true when archived
   */
  public boolean isArchived() {
    return archivedAt != null;
  }
}
