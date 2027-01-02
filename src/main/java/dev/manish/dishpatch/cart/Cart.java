package dev.manish.dishpatch.cart;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.pricing.Fulfillment;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What a customer wants to order, before it is checked.
 *
 * @param locationId the location
 * @param fulfillment pickup or delivery
 * @param delivery where to deliver, for delivery; {@code null} for pickup
 * @param lines what to order, at least one line
 * @param requestedTime when the customer wants it, or {@code null} for as soon as possible
 * @param catering whether it is a catering order (KAN-304), which has its own menu, hours and
 *     limits
 */
public record Cart(
    UUID locationId,
    Fulfillment fulfillment,
    Delivery delivery,
    List<Line> lines,
    Instant requestedTime,
    boolean catering) {

  /** The most lines a cart may hold. */
  public static final int MAX_LINES = 50;

  /** The most units of one line of an everyday order. */
  public static final int MAX_QUANTITY = 50;

  /** The most units of one line of a catering order, as the order tables allow. */
  public static final int MAX_CATERING_QUANTITY = 500;

  /** The longest note for the kitchen, as the order tables allow. */
  public static final int MAX_INSTRUCTIONS = 500;

  /**
   * Checks the parts are present and copies the lines.
   *
   * @throws IllegalArgumentException if an everyday order has a line of more than {@link
   *     #MAX_QUANTITY}
   */
  public Cart {
    Objects.requireNonNull(locationId, "locationId");
    Objects.requireNonNull(fulfillment, "fulfillment");
    lines = List.copyOf(lines);
    if (!catering && lines.stream().anyMatch(line -> line.quantity() > MAX_QUANTITY)) {
      throw new IllegalArgumentException("Quantity must be 1 to %d".formatted(MAX_QUANTITY));
    }
  }

  /**
   * How many units are ordered, over all lines.
   *
   * @return the sum of the lines' quantities
   */
  public int units() {
    return lines.stream().mapToInt(Line::quantity).sum();
  }

  /**
   * One line: an item, how many, and the choices made for it.
   *
   * @param itemId the menu item
   * @param quantity how many units
   * @param choiceIds the modifier choices picked; one that may be picked more than once is there
   *     each time (KAN-503)
   * @param specialInstructions the customer's note for the kitchen, saved as typed (BR-012); empty
   *     for none
   * @param customItem in place of the menu item, what staff named and priced themselves
   * @param without what staff leave out of it, such as "Onion", which changes no price
   */
  public record Line(
      @Nullable UUID itemId,
      int quantity,
      List<UUID> choiceIds,
      String specialInstructions,
      @Nullable CustomItem customItem,
      List<String> without) {

    /**
     * Checks the parts are present and copies the choices.
     *
     * @throws IllegalArgumentException if the quantity is outside 1 to {@link
     *     #MAX_CATERING_QUANTITY}, or it names not exactly one of a menu item and a custom one
     */
    public Line {
      if ((itemId == null) == (customItem == null)) {
        throw new IllegalArgumentException("A line is a menu item or a custom one");
      }
      if (quantity < 1 || quantity > MAX_CATERING_QUANTITY) {
        throw new IllegalArgumentException(
            "Quantity must be 1 to %d".formatted(MAX_CATERING_QUANTITY));
      }
      choiceIds = List.copyOf(choiceIds);
      without = List.copyOf(without);
      Objects.requireNonNull(specialInstructions, "specialInstructions");
    }

    /**
     * A line of a menu item.
     *
     * @param itemId the menu item
     * @param quantity how many units
     * @param choiceIds the modifier choices picked
     * @param specialInstructions the customer's note for the kitchen; empty for none
     */
    public Line(UUID itemId, int quantity, List<UUID> choiceIds, String specialInstructions) {
      this(itemId, quantity, choiceIds, specialInstructions, null, List.of());
    }

    /**
     * A line of something that is not on the menu, which only staff sell.
     *
     * @param item its name and price
     * @param quantity how many units
     * @param specialInstructions the note for the kitchen; empty for none
     * @return the line
     */
    public static Line custom(CustomItem item, int quantity, String specialInstructions) {
      return new Line(null, quantity, List.of(), specialInstructions, item, List.of());
    }
  }

  /**
   * Something that is not on the menu, sold at a till.
   *
   * @param name what staff call it
   * @param price what one costs, before tax
   */
  public record CustomItem(String name, BigDecimal price) {

    /** Checks the parts are present. */
    public CustomItem {
      Objects.requireNonNull(name, "name");
      Objects.requireNonNull(price, "price");
    }
  }

  /**
   * Where to deliver: a point, an address, or both. The address is where the driver goes, so it
   * alone decides the zone whenever it is given (KAN-328): it is looked up once and the answer
   * stored by the location module. A point counts only without an address, as when a customer
   * browses before entering one.
   *
   * @param address the street address, or {@code null}
   * @param latitude degrees north, or {@code null}
   * @param longitude degrees east, or {@code null}
   * @param anyway whether staff deliver there although it is outside every zone, or nobody can say
   *     where it is (KAN-488); never so for a customer's own order
   */
  public record Delivery(
      LocationProfiles.Address address, Double latitude, Double longitude, boolean anyway) {

    /**
     * A place that has to be in one of the location's zones.
     *
     * @param address the street address, or {@code null}
     * @param latitude degrees north, or {@code null}
     * @param longitude degrees east, or {@code null}
     */
    public Delivery(LocationProfiles.Address address, Double latitude, Double longitude) {
      this(address, latitude, longitude, false);
    }

    /**
     * Whether a point was given.
     *
     * @return true when both coordinates are present
     */
    public boolean hasPoint() {
      return latitude != null && longitude != null;
    }
  }
}
