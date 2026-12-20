package dev.manish.dishpatch.menu.domain;

import java.math.BigDecimal;
import java.util.Objects;

/** Checks shared by the menu entities, so each value is checked the same way everywhere. */
final class MenuRules {

  /** Not instantiated; the methods are static. */
  private MenuRules() {}

  /**
   * A trimmed name of 1 to {@code max} characters.
   *
   * @param name the name as entered
   * @param max the longest allowed
   * @return the trimmed name
   * @throws IllegalArgumentException if the name is blank or too long
   */
  static String name(String name, int max) {
    String trimmed = Objects.requireNonNull(name, "name").strip();
    if (trimmed.isEmpty() || trimmed.length() > max) {
      throw new IllegalArgumentException("A name must have 1 to %d characters".formatted(max));
    }
    return trimmed;
  }

  /**
   * Optional free text: blank becomes no value.
   *
   * @param text the text as entered
   * @param max the longest allowed
   * @return the trimmed text, or null when blank
   * @throws IllegalArgumentException if the text is too long
   */
  static String optionalText(String text, int max) {
    String trimmed = Objects.requireNonNull(text, "text").strip();
    if (trimmed.length() > max) {
      throw new IllegalArgumentException("Text can have at most %d characters".formatted(max));
    }
    return trimmed.isEmpty() ? null : trimmed;
  }

  /**
   * A price at most two decimal places and not negative.
   *
   * @param price the price
   * @return the price at scale 2
   * @throws IllegalArgumentException if the price is negative or has more than two decimals
   */
  static BigDecimal price(BigDecimal price) {
    Objects.requireNonNull(price, "price");
    if (price.signum() < 0 || price.stripTrailingZeros().scale() > 2) {
      throw new IllegalArgumentException("A price must be zero or more, with at most 2 decimals");
    }
    return price.setScale(2);
  }

  /**
   * A sort position of zero or more.
   *
   * @param sortOrder the position
   * @return the position
   * @throws IllegalArgumentException if the position is negative
   */
  static int sortOrder(int sortOrder) {
    if (sortOrder < 0) {
      throw new IllegalArgumentException("A sort position cannot be negative");
    }
    return sortOrder;
  }
}
