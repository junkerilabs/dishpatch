package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.menu.KitchenColor;
import java.util.Objects;

/**
 * A word that colors a comment on the kitchen's tickets, such as "spicy" in red.
 *
 * @param word the word or short phrase, 1 to 24 characters
 * @param color the color of a comment that has it
 */
public record WordColor(String word, KitchenColor color) {

  /** The longest word. */
  public static final int WORD_MAX = 24;

  /** Checks the word and takes off the spaces around it. */
  public WordColor {
    word = MenuRules.name(word, WORD_MAX);
    Objects.requireNonNull(color, "color");
  }
}
