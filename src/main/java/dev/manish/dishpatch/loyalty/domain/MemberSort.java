package dev.manish.dishpatch.loyalty.domain;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Optional;

/**
 * What staff may sort the member list by (KAN-127), with the property name the API uses and how a
 * sort value is written into a page cursor and read back. Pure.
 */
public enum MemberSort {

  /** The points a member can spend. */
  BALANCE("balance", Kind.NUMBER),

  /** The points a member earned all time. */
  LIFETIME_POINTS("lifetimePoints", Kind.NUMBER),

  /** The last earn, bonus, redemption or adjustment; members with none sort as the oldest. */
  LAST_ACTIVITY("lastActivityAt", Kind.TIME),

  /** The member's name, without regard to case. */
  NAME("name", Kind.TEXT),

  /** When the user became a member. */
  JOINED("joinedAt", Kind.TIME);

  private final String property;
  private final Kind kind;

  /** Binds each sort to its property and the type of its values. */
  MemberSort(String property, Kind kind) {
    this.property = property;
    this.kind = kind;
  }

  /**
   * The sort for a property name the API takes.
   *
   * @param property such as {@code balance}
   * @return the sort, or empty for any other name
   */
  public static Optional<MemberSort> byProperty(String property) {
    return Arrays.stream(values()).filter(sort -> sort.property.equals(property)).findFirst();
  }

  /**
   * The property name the API takes for this sort.
   *
   * @return the name
   */
  public String property() {
    return property;
  }

  /**
   * Writes a sort value, as read from a member row, for a page cursor.
   *
   * @param value an {@link Integer}, an {@link Instant} or a {@link String}, by the sort
   * @return the text
   */
  public String format(Object value) {
    return value.toString();
  }

  /**
   * Reads a sort value back from a page cursor.
   *
   * @param text what {@link #format} wrote
   * @return an {@link Integer}, an {@link Instant} or a {@link String}, by the sort
   * @throws IllegalArgumentException when the text is not a value of this sort, such as a cursor
   *     written for another sort or changed by hand
   */
  public Object parse(String text) {
    try {
      return switch (kind) {
        case NUMBER -> Integer.valueOf(text);
        case TIME -> Instant.parse(text);
        case TEXT -> text;
      };
    } catch (DateTimeParseException badTime) {
      throw new IllegalArgumentException("Not a time: %s".formatted(text), badTime);
    }
  }

  /** The type of a sort's values. */
  private enum Kind {
    NUMBER,
    TIME,
    TEXT
  }
}
