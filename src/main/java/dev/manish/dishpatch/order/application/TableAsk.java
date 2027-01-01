package dev.manish.dishpatch.order.application;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Where staff seat the guests of an order and how its dishes are served, as they ask for it
 * (KAN-485, KAN-486). For an order that exists, what is left out stays as it was.
 *
 * @param tableId the table; empty for none, or as it was
 * @param guests how many guests; empty when staff did not say, or as it was
 * @param lines how each new line is served, in the order of the lines
 */
public record TableAsk(Optional<UUID> tableId, Optional<Integer> guests, List<LineAsk> lines) {

  /** Copies the lines. */
  public TableAsk {
    Objects.requireNonNull(tableId, "tableId");
    Objects.requireNonNull(guests, "guests");
    lines = List.copyOf(lines);
  }

  /**
   * An order without a table or courses, as customers place them.
   *
   * @param lines how many lines it has
   * @return nothing asked
   */
  public static TableAsk none(int lines) {
    return new TableAsk(
        Optional.empty(), Optional.empty(), Collections.nCopies(lines, LineAsk.NONE));
  }

  /**
   * How a dish is served.
   *
   * @param seat the guest's place, or 0 for the whole table; empty for as it was
   * @param courseId the course; empty for none, or as it was
   * @param held whether it waits for its course to be sent; empty for no, or as it was
   */
  public record LineAsk(Optional<Integer> seat, Optional<UUID> courseId, Optional<Boolean> held) {

    /** Nothing said. */
    public static final LineAsk NONE =
        new LineAsk(Optional.empty(), Optional.empty(), Optional.empty());
  }
}
