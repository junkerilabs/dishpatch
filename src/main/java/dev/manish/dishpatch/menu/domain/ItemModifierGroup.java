package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.UUID;

/**
 * One modifier group offered with an item, at a position. Created and removed only through {@link
 * MenuItem#offerModifierGroups}.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "menu_item_modifier_groups")
public class ItemModifierGroup extends TenantOwnedEntity {

  // Written for the join column only; the item reaches its groups, never the other way round.
  @SuppressWarnings("UnusedVariable")
  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "item_id", nullable = false, updatable = false)
  private MenuItem item;

  @Column(nullable = false)
  private UUID groupId;

  @Column(nullable = false)
  private int sortOrder;

  /** For Hibernate, which creates instances when it loads rows. */
  protected ItemModifierGroup() {}

  /**
   * Links a group to an item.
   *
   * @param item the item
   * @param groupId the modifier group
   * @param sortOrder its position among the item's groups
   */
  ItemModifierGroup(MenuItem item, UUID groupId, int sortOrder) {
    this.item = item;
    this.groupId = groupId;
    this.sortOrder = sortOrder;
  }

  /**
   * The modifier group.
   *
   * @return the group id
   */
  public UUID getGroupId() {
    return groupId;
  }

  /**
   * The position among the item's groups.
   *
   * @return the position
   */
  public int getSortOrder() {
    return sortOrder;
  }
}
