package dev.manish.dishpatch.shared.paging;

import java.util.Objects;

/**
 * One key of a sort.
 *
 * @param property the property to sort by, from the endpoint's allow-list
 * @param direction ascending or descending
 */
public record SortField(String property, Direction direction) {

  /** The sort direction. */
  public enum Direction {
    /** Smallest first. */
    ASC,
    /** Largest first. */
    DESC
  }

  /** Checks that both parts are present. */
  public SortField {
    Objects.requireNonNull(property, "property");
    Objects.requireNonNull(direction, "direction");
  }
}
