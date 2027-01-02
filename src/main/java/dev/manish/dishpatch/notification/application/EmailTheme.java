package dev.manish.dishpatch.notification.application;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The values of one website theme that an email uses, from {@code mail/site-themes.json}, which
 * {@code scripts/site-themes.mjs} writes from the storefront's own theme files.
 *
 * @param mode whether the theme is {@code light} or {@code dark}
 * @param colors the colors by role
 * @param heading the heading's type
 * @param body the font families of everything else
 * @param corners how round cards and buttons are
 * @param button how a button's words are set
 * @param band the patterned band above the header, or {@code null} for a theme without one
 */
record EmailTheme(
    String mode,
    EmailColors colors,
    Heading heading,
    String body,
    Corners corners,
    Button button,
    @Nullable Band band) {

  /**
   * The heading's type, in CSS's own words.
   *
   * @param family the font families, ending in ones every device has
   * @param weight the weight
   * @param style upright or italic
   * @param stretch the width
   * @param transform capitals or as written
   * @param tracking the space between letters
   */
  record Heading(
      String family,
      String weight,
      String style,
      String stretch,
      String transform,
      String tracking) {}

  /**
   * How round the corners are, as CSS lengths.
   *
   * @param card a card's corners
   * @param button a button's corners
   */
  record Corners(String card, String button) {}

  /**
   * How a button's words are set, in CSS's own words.
   *
   * @param transform capitals or as written
   * @param tracking the space between letters
   */
  record Button(String transform, String tracking) {}

  /**
   * A band of colored cells.
   *
   * @param height a row's height in pixels
   * @param rounded whether the cells hang down with round ends
   * @param bottom whether the band is also under the email
   * @param cells how many cells a row has
   * @param pattern each row's colors, a role's name or {@code #RRGGBB}, repeated over its cells
   */
  record Band(int height, boolean rounded, boolean bottom, int cells, List<List<String>> pattern) {}
}
