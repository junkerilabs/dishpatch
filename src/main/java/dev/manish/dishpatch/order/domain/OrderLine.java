package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.menu.KitchenRouting.Station;
import dev.manish.dishpatch.pricing.PriceLine;
import dev.manish.dishpatch.pricing.PricedLine;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.BatchSize;

/**
 * One line of an order, with the item and its prices as they were when the order was placed.
 * Created only by {@link Order}.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "order_items")
public class OrderLine extends TenantOwnedEntity {

  // Written for the join column only; the order reaches its lines, never the other way round.
  @SuppressWarnings("UnusedVariable")
  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "order_id", nullable = false, updatable = false)
  private Order order;

  @Column(nullable = false)
  private int lineNumber;

  @Column(nullable = false)
  private UUID menuItemId;

  @Column(nullable = false)
  private String itemName;

  @Column(nullable = false)
  private BigDecimal itemPrice;

  @Column(nullable = false)
  private BigDecimal unitPrice;

  @Column(nullable = false)
  private int quantity;

  @Column(nullable = false)
  private BigDecimal lineTotal;

  @Column(nullable = false)
  private BigDecimal discountShare;

  @Column(nullable = false)
  private BigDecimal taxShare;

  @Column(nullable = false)
  private int refundedQuantity; // skipcq: JAVA-E1065 read from the column by Hibernate

  private String specialInstructions;

  @Column(updatable = false)
  private UUID stationId;

  @Column(updatable = false)
  private String stationName;

  @OneToMany(mappedBy = "line", cascade = CascadeType.ALL)
  @BatchSize(size = Order.LINES_BATCH)
  private List<OrderLineModifier> modifiers = new ArrayList<>();

  /** For Hibernate, which creates instances when it loads rows. */
  protected OrderLine() {}

  /**
   * Snapshots a line.
   *
   * @param order the order
   * @param lineNumber the line's number on the order, from 1
   * @param line the line being placed
   */
  OrderLine(Order order, int lineNumber, NewOrderLine line) {
    this.order = order;
    this.lineNumber = lineNumber;
    this.menuItemId = line.menuItemId();
    this.itemName = line.itemName().strip();
    this.itemPrice = line.itemPrice();
    this.unitPrice = line.priced().unitPrice().amount();
    this.quantity = line.priced().quantity();
    this.lineTotal = line.priced().lineTotal().amount();
    this.discountShare = line.priced().discountShare().amount();
    this.taxShare = line.priced().taxShare().amount();
    this.specialInstructions =
        line.specialInstructions().isBlank() ? null : line.specialInstructions();
    this.stationId = line.station().map(Station::id).orElse(null);
    this.stationName = line.station().map(Station::name).orElse(null);
    for (NewOrderLine.Modifier modifier : line.modifiers()) {
      modifiers.add(new OrderLineModifier(this, modifier));
    }
  }

  /**
   * The kitchen station that makes the line, with its name when the order was placed.
   *
   * @return the station, or empty when the line is for expo alone
   */
  public Optional<Station> getStation() {
    return Optional.ofNullable(stationId).map(id -> new Station(id, stationName));
  }

  /**
   * The line's number on the order.
   *
   * @return the number, from 1
   */
  public int getLineNumber() {
    return lineNumber;
  }

  /**
   * The menu item that was ordered.
   *
   * @return the item id
   */
  public UUID getMenuItemId() {
    return menuItemId;
  }

  /**
   * The item's name when ordered.
   *
   * @return the name
   */
  public String getItemName() {
    return itemName;
  }

  /**
   * The item's price when ordered, before modifiers.
   *
   * @return the price
   */
  public BigDecimal getItemPrice() {
    return itemPrice;
  }

  /**
   * The price of one unit with its modifiers.
   *
   * @return the unit price
   */
  public BigDecimal getUnitPrice() {
    return unitPrice;
  }

  /**
   * How many units.
   *
   * @return the quantity
   */
  public int getQuantity() {
    return quantity;
  }

  /**
   * The unit price times the quantity.
   *
   * @return the line total
   */
  public BigDecimal getLineTotal() {
    return lineTotal;
  }

  /**
   * The line's share of the order's discount.
   *
   * @return the share
   */
  public BigDecimal getDiscountShare() {
    return discountShare;
  }

  /**
   * The line's share of the order's tax.
   *
   * @return the share
   */
  public BigDecimal getTaxShare() {
    return taxShare;
  }

  /**
   * What the line was priced from.
   *
   * @param currency the order's currency
   * @return the item's price, its modifiers' and the quantity
   */
  PriceLine priceLine(Currency currency) {
    return new PriceLine(
        new Money(itemPrice, currency),
        modifiers.stream().map(choice -> new Money(choice.getPriceDelta(), currency)).toList(),
        quantity);
  }

  /** Takes over the line's shares of the order's new discount and tax. */
  void share(PricedLine priced) {
    discountShare = priced.discountShare().amount();
    taxShare = priced.taxShare().amount();
  }

  /**
   * Gives back some units of this line.
   *
   * @param units how many
   * @throws IllegalArgumentException if that is not positive or more than are left
   */
  void refund(int units) {
    if (units <= 0 || refundedQuantity + units > quantity) {
      throw new IllegalArgumentException(
          "Cannot refund %d of %d units left".formatted(units, quantity - refundedQuantity));
    }
    refundedQuantity += units;
  }

  /**
   * How many units have been refunded.
   *
   * @return the refunded units
   */
  public int getRefundedQuantity() {
    return refundedQuantity;
  }

  /**
   * The customer's note for the kitchen.
   *
   * @return the note, or empty when there is none
   */
  public Optional<String> getSpecialInstructions() {
    return Optional.ofNullable(specialInstructions);
  }

  /**
   * The chosen modifiers, as they were when ordered.
   *
   * @return the modifiers
   */
  public List<OrderLineModifier> getModifiers() {
    return List.copyOf(modifiers);
  }
}
