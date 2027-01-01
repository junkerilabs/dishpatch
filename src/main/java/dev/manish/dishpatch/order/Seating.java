package dev.manish.dishpatch.order;

import dev.manish.dishpatch.menu.DiningRooms;
import dev.manish.dishpatch.menu.DiningRooms.Seat;
import java.util.Objects;
import java.util.Optional;

/**
 * Where the guests of an order sit and how many they are (KAN-485).
 *
 * @param table the table with its name when they sat down; empty for none
 * @param guests how many they are; empty when staff did not say
 */
public record Seating(Optional<Seat> table, Optional<Integer> guests) {

  /** No table, and nobody counted the guests. */
  public static final Seating NONE = new Seating(Optional.empty(), Optional.empty());

  /** The most guests of one order. */
  public static final int GUESTS_MAX = DiningRooms.GUESTS_MAX;

  /**
   * Checks the parts.
   *
   * @throws IllegalArgumentException if there are less than one or more than 999 guests
   */
  public Seating {
    Objects.requireNonNull(table, "table");
    Objects.requireNonNull(guests, "guests");
    if (guests.filter(count -> count < 1 || count > GUESTS_MAX).isPresent()) {
      throw new IllegalArgumentException("An order has 1 to %d guests".formatted(GUESTS_MAX));
    }
  }

  /**
   * What staff call the table: "Table 12" for one that is only numbered, and the name of any other.
   *
   * @return the words, or empty without a table
   */
  public Optional<String> tableLabel() {
    return table
        .map(Seat::name)
        .map(name -> Character.isDigit(name.charAt(0)) ? "Table %s".formatted(name) : name);
  }
}
