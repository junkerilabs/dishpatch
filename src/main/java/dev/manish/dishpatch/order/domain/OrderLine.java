package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.menu.DiningRooms.Course;
import dev.manish.dishpatch.menu.KitchenRouting.Station;
import dev.manish.dishpatch.order.LineService;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.pricing.PriceLine;
import dev.manish.dishpatch.pricing.PricedLine;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.BatchSize;
import org.jspecify.annotations.Nullable;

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
  @JoinColumn(name = "order_id", nullable = false)
  private Order order;

  @Column(nullable = false)
  private int lineNumber;

  // None for an item that staff named and priced themselves.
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

  // What staff took off this line alone.
  @Embedded private GivenLineDiscount staffDiscount;

  // What came off this line by itself, without staff or a code, and for how many of its dishes.
  // The name is for what is off the dish; the line's part of what is off the whole order has none.
  @Column(nullable = false)
  private BigDecimal automaticDiscount = BigDecimal.ZERO.setScale(2);

  @Column(nullable = false)
  private int automaticDiscountUnits;

  private String automaticDiscountName;

  // When it was added, for a line that did not come with the order, and when staff last asked for
  // more of it than the units before. Discounts run at some hours only.
  private Instant orderedAt;

  private Integer orderedUnits;

  private Instant raisedAt;

  @Column(updatable = false)
  private UUID stationId;

  @Column(updatable = false)
  private String stationName;

  // For whom at the table it is, and the course it is served with.
  private Integer seat;

  private UUID courseId;

  private String courseName;

  private Integer courseNumber;

  // On the order and its bill, and not yet the kitchen's.
  @Column(nullable = false)
  private boolean held;

  private Instant sentAt;

  private Instant servedAt;

  // What staff did to it after the order was placed, and when.
  @Enumerated(EnumType.STRING)
  private OrderView.LineChange.Kind change;

  private Instant changedAt;

  private Integer quantityBefore;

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
    serve(line.service());
    for (NewOrderLine.Modifier modifier : line.modifiers()) {
      modifiers.add(new OrderLineModifier(this, modifier));
    }
  }

  /**
   * A line that staff add to an order after it was placed. A held one is no news to the kitchen.
   *
   * @param order the order
   * @param lineNumber a number no line of the order had
   * @param line the line
   * @param now when
   * @return the line
   */
  static OrderLine added(Order order, int lineNumber, NewOrderLine line, Instant now) {
    OrderLine added = new OrderLine(order, lineNumber, line);
    added.orderedAt = now;
    if (!added.held) {
      added.change = OrderView.LineChange.Kind.ADDED;
      added.changedAt = now;
    }
    return added;
  }

  /** The line goes to another check as it is; the kitchen has nothing else to make. */
  void moveTo(Order target, int number) {
    orderedAt = getOrderedAt();
    order = target;
    lineNumber = number;
    change = null;
    changedAt = null;
    quantityBefore = null;
  }

  /**
   * Leaves some units on this line and puts the others on one of their own.
   *
   * @param units how many go, fewer than there are
   * @param target the order they go to
   * @param number a number no line of that order had
   * @return the new line
   */
  OrderLine split(int units, Order target, int number) {
    OrderLine part = new OrderLine();
    part.order = target;
    part.lineNumber = number;
    part.menuItemId = menuItemId;
    part.itemName = itemName;
    part.itemPrice = itemPrice;
    part.unitPrice = unitPrice;
    part.orderedAt = getOrderedAt();
    if (raisedAt != null) {
      part.raisedAt = raisedAt;
      part.orderedUnits = Math.min(units, orderedUnits);
      orderedUnits -= part.orderedUnits;
      part.forgetRaise(units);
      forgetRaise(quantity - units);
    }
    part.discountShare = BigDecimal.ZERO.setScale(2);
    part.taxShare = BigDecimal.ZERO.setScale(2);
    part.specialInstructions = specialInstructions;
    part.stationId = stationId;
    part.stationName = stationName;
    part.serve(getService());
    modifiers.forEach(modifier -> part.modifiers.add(modifier.copyTo(part)));
    if (staffDiscount != null) {
      part.staffDiscount = staffDiscount.goingWith(units, quantity);
      staffDiscount = staffDiscount.without(part.staffDiscount);
    }
    part.count(units);
    count(quantity - units);
    return part;
  }

  /** Dishes that were all ordered at one time need no second one. */
  private void forgetRaise(int units) {
    if (raisedAt == null) {
      return;
    }
    if (orderedUnits == 0) {
      orderedAt = raisedAt;
    }
    if (orderedUnits == 0 || orderedUnits >= units) {
      orderedUnits = null;
      raisedAt = null;
    }
  }

  private void count(int units) {
    useAutomatic(BigDecimal.ZERO.setScale(2), 0, null);
    quantity = units;
    lineTotal = unitPrice.multiply(BigDecimal.valueOf(units));
  }

  /**
   * Puts the line at another place of the table.
   *
   * @param place the seat, or {@code null} for the whole table
   */
  public void seatAt(@Nullable Integer place) {
    seat = place;
  }

  private void serve(LineService service) {
    seat = service.seat().orElse(null);
    courseId = service.course().map(Course::id).orElse(null);
    courseName = service.course().map(Course::name).orElse(null);
    courseNumber = service.course().map(Course::number).orElse(null);
    held = service.held();
    sentAt = service.sentAt().orElse(null);
    servedAt = service.servedAt().orElse(null);
  }

  /**
   * For whom at the table the line is, and the course it is served with.
   *
   * @return the seat, the course and whether the kitchen still waits for it
   */
  public LineService getService() {
    return new LineService(
        Optional.ofNullable(seat),
        Optional.ofNullable(courseId).map(id -> new Course(id, courseName, courseNumber)),
        held,
        Optional.ofNullable(sentAt),
        Optional.ofNullable(servedAt));
  }

  /**
   * Whether the line waits for staff to send its course.
   *
   * @return true while the kitchen does not make it
   */
  public boolean isHeld() {
    return held;
  }

  /**
   * Notes that the dish was taken out to the table, or that it was not.
   *
   * @param at when, or {@code null} for not yet
   */
  void takeOut(@Nullable Instant at) {
    servedAt = at;
  }

  /** Gives a held line to the kitchen, which sees it as new. */
  void send(Instant now) {
    held = false;
    sentAt = now;
    change = OrderView.LineChange.Kind.ADDED;
    changedAt = now;
    quantityBefore = null;
  }

  /** Whether the line is already as much and with the same note. */
  boolean is(StaffChange.KeptLine kept) {
    return kept.quantity() == quantity
        && kept.specialInstructions().equals(Objects.requireNonNullElse(specialInstructions, ""));
  }

  /**
   * Takes over another quantity, note, seat or course. The kitchen hears of a quantity and a note,
   * and of a held line only once it is sent.
   */
  void change(StaffChange.KeptLine kept, Instant now) {
    final boolean wasHeld = held;
    kept.service().ifPresent(this::serve);
    String note = kept.specialInstructions().isBlank() ? null : kept.specialInstructions();
    boolean another = kept.quantity() != quantity;
    if (another) {
      reorder(kept.quantity(), now);
    }
    if (wasHeld) {
      quantity = kept.quantity();
      lineTotal = unitPrice.multiply(BigDecimal.valueOf(quantity));
      specialInstructions = note;
      if (!isHeld()) {
        send(now);
      }
      return;
    }
    if (!another && Objects.equals(note, specialInstructions)) {
      return;
    }
    change = OrderView.LineChange.Kind.CHANGED;
    changedAt = now;
    quantityBefore = another ? quantity : null;
    if (kept.quantity() > quantity) {
      servedAt = null;
    }
    quantity = kept.quantity();
    lineTotal = unitPrice.multiply(BigDecimal.valueOf(quantity));
    // Its share is worked out with the new price. Until then it is no more than the line costs.
    discountShare = discountShare.min(lineTotal);
    specialInstructions = note;
  }

  /**
   * Keeps when which of its dishes were ordered. What comes off them by itself is worked out again
   * for as many as there are now.
   */
  private void reorder(int units, Instant now) {
    useAutomatic(BigDecimal.ZERO.setScale(2), 0, null);
    if (units > quantity) {
      orderedUnits = quantity;
      raisedAt = now;
    } else {
      forgetRaise(units);
    }
  }

  /** Takes the line off, with what it had of the order's discount and tax. */
  void remove(Instant now) {
    change = OrderView.LineChange.Kind.REMOVED;
    changedAt = now;
    quantityBefore = null;
    staffDiscount = null;
    useAutomatic(BigDecimal.ZERO.setScale(2), 0, null);
    discountShare = BigDecimal.ZERO.setScale(discountShare.scale());
    taxShare = BigDecimal.ZERO.setScale(taxShare.scale());
  }

  /**
   * Whether staff changed the line at a time.
   *
   * @param at the time of one of the order's changes
   * @return true when that change was about this line
   */
  public boolean isChangedAt(Instant at) {
    return at.equals(changedAt);
  }

  /**
   * What staff last did to the line.
   *
   * @return what, or empty when the line is as it was placed
   */
  public Optional<OrderView.LineChange> getChange() {
    return Optional.ofNullable(change).map(kind -> new OrderView.LineChange(kind, quantityBefore));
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
   * @return the item id, or empty for one that staff named and priced themselves
   */
  public Optional<UUID> getMenuItemId() {
    return Optional.ofNullable(menuItemId);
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
   * What staff took off this line alone (KAN-490), as part of {@link #getDiscountShare}.
   *
   * @return the discount, or empty for none
   */
  public Optional<GivenLineDiscount> getStaffDiscount() {
    return Optional.ofNullable(staffDiscount);
  }

  /**
   * What came off this line alone.
   *
   * @return the amount, zero for nothing
   */
  public BigDecimal staffDiscountAmount() {
    return staffDiscount == null ? BigDecimal.ZERO : staffDiscount.amount();
  }

  /** Takes this off the line, in place of what came off it before; {@code null} for nothing. */
  void discount(@Nullable GivenLineDiscount given) {
    staffDiscount = given;
    // Worked out again right after: a dish has one discount.
    useAutomatic(BigDecimal.ZERO.setScale(2), 0, null);
  }

  /**
   * What came off this line by itself (KAN-519), as part of {@link #getDiscountShare}.
   *
   * @return the amount, zero for nothing
   */
  public BigDecimal getAutomaticDiscount() {
    return automaticDiscount;
  }

  /**
   * For how many of its dishes that is.
   *
   * @return the units, zero for nothing
   */
  public int getAutomaticDiscountUnits() {
    return automaticDiscountUnits;
  }

  /**
   * What is off the dish, by name.
   *
   * @return the name, or empty for nothing and for the line's part of what is off the whole order
   */
  public Optional<String> getAutomaticDiscountName() {
    return Optional.ofNullable(automaticDiscountName);
  }

  /** Takes this off the line by itself, in place of what came off before. */
  void useAutomatic(BigDecimal off, int units, @Nullable String name) {
    automaticDiscount = off;
    automaticDiscountUnits = units;
    automaticDiscountName = name;
  }

  /**
   * All that came off this line alone, by staff and by itself.
   *
   * @return the amount, zero for nothing
   */
  public BigDecimal offAmount() {
    return staffDiscountAmount().add(automaticDiscount);
  }

  private Instant getOrderedAt() {
    return orderedAt == null ? order.getPlacedAt() : orderedAt;
  }

  /**
   * When its dishes were ordered.
   *
   * @return how many at which time, together the line's quantity
   */
  public Map<Instant, Integer> getOrdered() {
    Map<Instant, Integer> ordered = new LinkedHashMap<>();
    ordered.put(getOrderedAt(), raisedAt == null ? quantity : orderedUnits);
    if (raisedAt != null) {
      ordered.merge(raisedAt, quantity - orderedUnits, Integer::sum);
    }
    return ordered;
  }

  /** What the line's discount comes to for as many as the line has now. */
  void workOutStaffDiscount() {
    if (staffDiscount != null) {
      staffDiscount = staffDiscount.comingTo(staffDiscount.asked().off(unitPrice, quantity));
    }
  }

  /** Keeps the line's discount to less, because no manager agreed to more. */
  void limitStaffDiscount(BigDecimal most) {
    if (staffDiscount != null) {
      staffDiscount = staffDiscount.comingTo(most);
    }
  }

  /**
   * What the line was priced from.
   *
   * @param currency the order's currency
   * @return the item's price, its modifiers', the quantity and what came off the line
   */
  PriceLine priceLine(Currency currency) {
    return new PriceLine(
        new Money(itemPrice, currency),
        modifiers.stream().map(choice -> new Money(choice.getPriceDelta(), currency)).toList(),
        quantity,
        new Money(offAmount(), currency));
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
