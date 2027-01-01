package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

/**
 * A modifier choice on an order line, with its names and price as they were. Created only by {@link
 * OrderLine}.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "order_item_modifiers")
public class OrderLineModifier extends TenantOwnedEntity {

  // Written for the join column only; the line reaches its modifiers, never the other way round.
  @SuppressWarnings("UnusedVariable")
  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "order_item_id", nullable = false, updatable = false)
  private OrderLine line;

  private UUID modifierChoiceId;

  @Column(nullable = false)
  private String groupName;

  @Column(nullable = false)
  private String choiceName;

  @Column(nullable = false)
  private BigDecimal priceDelta;

  /** For Hibernate, which creates instances when it loads rows. */
  protected OrderLineModifier() {}

  /**
   * Snapshots a chosen modifier.
   *
   * @param line the order line
   * @param modifier the modifier as chosen
   */
  OrderLineModifier(OrderLine line, NewOrderLine.Modifier modifier) {
    this.line = line;
    this.modifierChoiceId = modifier.choiceId();
    this.groupName = modifier.groupName().strip();
    this.choiceName = modifier.choiceName().strip();
    this.priceDelta = modifier.priceDelta();
  }

  /** The same choice on a part of the line that goes to another check. */
  OrderLineModifier copyTo(OrderLine part) {
    OrderLineModifier copy = new OrderLineModifier();
    copy.line = part;
    copy.modifierChoiceId = modifierChoiceId;
    copy.groupName = groupName;
    copy.choiceName = choiceName;
    copy.priceDelta = priceDelta;
    return copy;
  }

  /**
   * The menu choice. One picked twice is there twice.
   *
   * @return the choice id, or empty for what staff left out of the dish (KAN-503)
   */
  public Optional<UUID> getModifierChoiceId() {
    return Optional.ofNullable(modifierChoiceId);
  }

  /**
   * The group's name when ordered.
   *
   * @return the name
   */
  public String getGroupName() {
    return groupName;
  }

  /**
   * The choice's name when ordered.
   *
   * @return the name
   */
  public String getChoiceName() {
    return choiceName;
  }

  /**
   * What the choice added to the price.
   *
   * @return the price delta
   */
  public BigDecimal getPriceDelta() {
    return priceDelta;
  }
}
