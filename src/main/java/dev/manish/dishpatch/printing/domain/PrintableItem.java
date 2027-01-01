package dev.manish.dishpatch.printing.domain;

import static java.util.Objects.requireNonNull;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;

/**
 * One ordered item as it prints.
 *
 * @param name the item's name at the time of the order
 * @param quantity how many were ordered
 * @param unitPrice the price of one, add-ons included
 * @param addOns the chosen add-ons and modifiers
 * @param notes the customer's instructions for this item, or empty
 * @param change what staff did to it since the last ticket, such as "ADDED", or empty
 * @param course the course it is served with, or empty (KAN-486)
 * @param seat the guest's place at the table, or empty for a dish that the table shares (KAN-485)
 * @param off what came off it alone, or {@link Off#NONE}
 */
public record PrintableItem(
    String name,
    int quantity,
    BigDecimal unitPrice,
    List<AddOn> addOns,
    String notes,
    String change,
    String course,
    Optional<Integer> seat,
    Off off) {

  /** Requires every part and a positive quantity; copies the add-ons. */
  public PrintableItem {
    requireNonNull(name, "name");
    if (quantity <= 0) {
      throw new IllegalArgumentException("quantity must be positive, got %d".formatted(quantity));
    }
    requireNonNull(unitPrice, "unitPrice");
    addOns = List.copyOf(addOns);
    requireNonNull(notes, "notes");
    requireNonNull(change, "change");
    requireNonNull(off, "off");
    requireNonNull(course, "course");
    requireNonNull(seat, "seat");
  }

  /**
   * An item for the whole table that is served with no course.
   *
   * @param name the item's name at the time of the order
   * @param quantity how many were ordered
   * @param unitPrice the price of one, add-ons included
   * @param addOns the chosen add-ons and modifiers
   * @param notes the customer's instructions for this item, or empty
   * @param change what staff did to it since, or empty
   */
  public PrintableItem(
      String name,
      int quantity,
      BigDecimal unitPrice,
      List<AddOn> addOns,
      String notes,
      String change) {
    this(name, quantity, unitPrice, addOns, notes, change, "", Optional.empty(), Off.NONE);
  }

  /**
   * An item as it was ordered.
   *
   * @param name the item's name at the time of the order
   * @param quantity how many were ordered
   * @param unitPrice the price of one, add-ons included
   * @param addOns the chosen add-ons and modifiers
   * @param notes the customer's instructions for this item, or empty
   */
  public PrintableItem(
      String name, int quantity, BigDecimal unitPrice, List<AddOn> addOns, String notes) {
    this(name, quantity, unitPrice, addOns, notes, "");
  }

  /**
   * As many of the same dish, with their part of what came off it.
   *
   * @param count how many, at most {@code quantity}
   * @return the item
   */
  public PrintableItem times(int count) {
    return new PrintableItem(
        name, count, unitPrice, addOns, notes, change, course, seat, off.of(count, quantity));
  }

  /**
   * What all of them cost, after what came off them.
   *
   * @return the amount
   */
  public BigDecimal total() {
    return unitPrice.multiply(BigDecimal.valueOf(quantity)).subtract(off.amount());
  }

  /**
   * What came off one item.
   *
   * @param words what it is, such as "10% off", or empty for nothing
   * @param amount how much, as a positive amount
   */
  public record Off(String words, BigDecimal amount) {

    /** Nothing came off. */
    public static final Off NONE = new Off("", BigDecimal.ZERO);

    /** Requires both parts. */
    public Off {
      requireNonNull(words, "words");
      requireNonNull(amount, "amount");
    }

    private Off of(int count, int quantity) {
      return count == quantity
          ? this
          : new Off(
              words,
              amount
                  .multiply(BigDecimal.valueOf(count))
                  .divide(BigDecimal.valueOf(quantity), amount.scale(), RoundingMode.HALF_UP));
    }
  }

  /**
   * A chosen add-on or modifier.
   *
   * @param group what it is a choice of, such as "Spice level", or empty
   * @param name what was chosen
   * @param unitPrice what it adds to one item, zero when free
   */
  public record AddOn(String group, String name, BigDecimal unitPrice) {

    /** Requires every part. */
    public AddOn {
      requireNonNull(group, "group");
      requireNonNull(name, "name");
      requireNonNull(unitPrice, "unitPrice");
    }
  }
}
