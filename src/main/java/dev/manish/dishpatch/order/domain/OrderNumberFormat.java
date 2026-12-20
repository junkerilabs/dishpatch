package dev.manish.dishpatch.order.domain;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/**
 * How a location's order numbers read. A location that keeps counting writes its prefix and the
 * number ({@code MS-1042}). A location that starts again at 1 each day adds its local date, so the
 * number stays unique at the location ({@code MS-261219-7}).
 *
 * @param prefix the location's prefix
 * @param resetsDaily whether numbering starts again at 1 each local day
 */
public record OrderNumberFormat(String prefix, boolean resetsDaily) {

  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyMMdd");

  /** Checks the prefix. */
  public OrderNumberFormat {
    Objects.requireNonNull(prefix, "prefix");
  }

  /**
   * Writes an order number.
   *
   * @param number the number from the location's sequence, from 1
   * @param localDate the location's local date it was given out on
   * @return the order number
   */
  public String format(long number, LocalDate localDate) {
    if (number < 1) {
      throw new IllegalArgumentException("Order numbers start at 1");
    }
    return resetsDaily ? prefix + DAY.format(localDate) + "-" + number : prefix + number;
  }
}
