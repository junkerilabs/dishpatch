package dev.manish.dishpatch.notification.application;

import java.util.List;
import java.util.stream.Stream;

/**
 * A theme's colors by role, as {@code #RRGGBB}. The roles have the storefront's names.
 *
 * <p>A restaurant's own color takes the main color's place by the website's rule ({@code
 * contrast.ts} in the storefront), so a button has the same color in both: one that would be too
 * faint is moved towards the text color, only as far as it needs. {@code EmailColorsTest} checks
 * the two against each other.
 *
 * @param bg the page
 * @param alt a second background, such as a panel on a card
 * @param card cards
 * @param ink text
 * @param mut quieter text
 * @param pri the main color, for buttons
 * @param on text on the main color
 * @param acc the second color, for decoration
 * @param line hairlines on a card
 */
record EmailColors(
    String bg,
    String alt,
    String card,
    String ink,
    String mut,
    String pri,
    String on,
    String acc,
    String line) {

  /** WCAG 2.2 AA for body text. */
  static final double MINIMUM_CONTRAST = 4.5;

  private static final int STEPS = 50;

  /**
   * These colors with a restaurant's own as the main color.
   *
   * @param brand the restaurant's color as {@code #rrggbb}
   * @return the colors, with the text on the main color still readable
   */
  EmailColors withBrand(String brand) {
    String main = readable(brand);
    String onMain =
        contrast(on, main) >= MINIMUM_CONTRAST
            ? on
            : Stream.of(bg, card, ink, "#FFFFFF", "#000000")
                .reduce((best, next) -> contrast(next, main) > contrast(best, main) ? next : best)
                .orElseThrow();
    return new EmailColors(bg, alt, card, ink, mut, main, onMain, acc, line);
  }

  /**
   * The main color where it is text, such as a link.
   *
   * @return the color, readable on every background
   */
  String link() {
    return readable(pri);
  }

  /**
   * The color of a role, or the color itself.
   *
   * @param role a role a theme's band uses, or {@code #RRGGBB}
   * @return the color
   */
  String of(String role) {
    return switch (role) {
      case "pri" -> pri;
      case "acc" -> acc;
      case "bg" -> bg;
      case "card" -> card;
      default -> role;
    };
  }

  /** The color, moved towards the text color until it can be read on every background. */
  private String readable(String color) {
    String shown = mix(color, ink, 0);
    for (int step = 1; step <= STEPS && !isReadable(shown); step++) {
      shown = mix(color, ink, (double) step / STEPS);
    }
    return shown;
  }

  private boolean isReadable(String color) {
    return List.of(bg, alt, card).stream()
        .allMatch(surface -> contrast(color, surface) >= MINIMUM_CONTRAST);
  }

  /**
   * The WCAG contrast ratio of two colors.
   *
   * @param one a color as {@code #rrggbb}
   * @param other another
   * @return the ratio, from 1 to 21
   */
  static double contrast(String one, String other) {
    double first = luminance(one);
    double second = luminance(other);
    return (Math.max(first, second) + 0.05) / (Math.min(first, second) + 0.05);
  }

  private static double luminance(String color) {
    return 0.2126 * light(color, 1) + 0.7152 * light(color, 3) + 0.0722 * light(color, 5);
  }

  private static double light(String color, int at) {
    double share = channel(color, at) / 255.0;
    return share <= 0.04045 ? share / 12.92 : Math.pow((share + 0.055) / 1.055, 2.4);
  }

  private static String mix(String from, String to, double share) {
    return "#%02X%02X%02X"
        .formatted(mixed(from, to, share, 1), mixed(from, to, share, 3), mixed(from, to, share, 5));
  }

  private static long mixed(String from, String to, double share, int at) {
    int start = channel(from, at);
    return Math.round(start + (channel(to, at) - start) * share);
  }

  private static int channel(String color, int at) {
    return Integer.parseInt(color, at, at + 2, 16);
  }
}
