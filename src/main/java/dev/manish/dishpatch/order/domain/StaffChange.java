package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.pricing.Fulfillment;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * An order as staff want it, in place of how they took it.
 *
 * @param fulfillment to go or to eat in
 * @param label what staff call the order by; empty for none
 * @param specialInstructions the note for the whole order; empty for none
 * @param guest who it is for, or empty to leave that as it is
 * @param schedule the later time it is for, or empty for as soon as possible
 * @param kept the lines that stay, by their id; every other line is taken off
 * @param added the new lines
 */
public record StaffChange(
    Fulfillment fulfillment,
    Optional<String> label,
    String specialInstructions,
    Optional<OrderCustomer.WalkIn> guest,
    Optional<NewOrder.Schedule> schedule,
    Map<UUID, KeptLine> kept,
    List<NewOrderLine> added) {

  /**
   * Checks the parts and copies the lines.
   *
   * @throws IllegalArgumentException if no line is left
   */
  public StaffChange {
    Objects.requireNonNull(fulfillment, "fulfillment");
    label = label.map(String::strip).filter(text -> !text.isEmpty());
    Objects.requireNonNull(specialInstructions, "specialInstructions");
    Objects.requireNonNull(guest, "guest");
    Objects.requireNonNull(schedule, "schedule");
    kept = Map.copyOf(kept);
    added = List.copyOf(added);
    if (kept.isEmpty() && added.isEmpty()) {
      throw new IllegalArgumentException("An order has at least one line");
    }
  }

  /**
   * How much of a line stays. Its item, choices and price are as ordered.
   *
   * @param quantity how many
   * @param specialInstructions the note for the kitchen; empty for none
   */
  public record KeptLine(int quantity, String specialInstructions) {

    /**
     * Checks the parts.
     *
     * @throws IllegalArgumentException if the quantity is below one
     */
    public KeptLine {
      if (quantity < 1) {
        throw new IllegalArgumentException("A line that stays has at least one unit");
      }
      Objects.requireNonNull(specialInstructions, "specialInstructions");
    }
  }
}
