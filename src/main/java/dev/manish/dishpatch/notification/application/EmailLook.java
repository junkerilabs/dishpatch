package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.notification.application.EmailTheme.Band;
import java.util.List;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;

/**
 * What the email templates read as {@code look}: one theme, ready to be written into {@code style}
 * attributes, because many mail programs drop or ignore anything else.
 *
 * @param theme the theme, with the restaurant's own color in it
 * @param site the restaurant's website, or {@code null} for the platform's own emails
 * @param fonts the stylesheet of the theme's fonts on that website, or {@code null}
 * @param logo the restaurant's logo, or {@code null} to show its name
 */
public record EmailLook(
    EmailTheme theme, @Nullable String site, @Nullable String fonts, @Nullable String logo) {

  /**
   * The color scheme the email asks mail programs to keep.
   *
   * @return such as {@code light only}
   */
  public String getScheme() {
    return theme.mode() + " only";
  }

  /**
   * The page's color.
   *
   * @return {@code #RRGGBB}
   */
  public String getPage() {
    return theme.colors().bg();
  }

  /**
   * The color of a panel on a card.
   *
   * @return {@code #RRGGBB}
   */
  public String getPanel() {
    return theme.colors().alt();
  }

  /**
   * A card's color.
   *
   * @return {@code #RRGGBB}
   */
  public String getCard() {
    return theme.colors().card();
  }

  /**
   * The text's color.
   *
   * @return {@code #RRGGBB}
   */
  public String getInk() {
    return theme.colors().ink();
  }

  /**
   * The color of quieter text.
   *
   * @return {@code #RRGGBB}
   */
  public String getQuiet() {
    return theme.colors().mut();
  }

  /**
   * The main color, for buttons.
   *
   * @return {@code #RRGGBB}
   */
  public String getBrand() {
    return theme.colors().pri();
  }

  /**
   * The color of text on the main color.
   *
   * @return {@code #RRGGBB}
   */
  public String getOnBrand() {
    return theme.colors().on();
  }

  /**
   * The main color where it is text.
   *
   * @return {@code #RRGGBB}
   */
  public String getLink() {
    return theme.colors().link();
  }

  /**
   * The color of hairlines.
   *
   * @return {@code #RRGGBB}
   */
  public String getLine() {
    return theme.colors().line();
  }

  /**
   * The font families of text.
   *
   * @return a CSS {@code font-family}
   */
  public String getFont() {
    return theme.body();
  }

  /**
   * The type of a heading. Where the theme's font loads, {@code font-synthesis} shows it as it is,
   * and where another stands in for it, that one is as heavy as the theme's.
   *
   * @return CSS declarations
   */
  public String getHeading() {
    EmailTheme.Heading heading = theme.heading();
    return ("font-family:%s;font-weight:%s;font-style:%s;font-stretch:%s;font-synthesis:none;"
            + "text-transform:%s;letter-spacing:%s;")
        .formatted(
            heading.family(),
            heading.weight(),
            heading.style(),
            heading.stretch(),
            heading.transform(),
            heading.tracking());
  }

  /**
   * The kind of letters headings have, which the layout's styles for Outlook go by.
   *
   * @return {@code serif} or {@code sans}
   */
  public String getHeadingKind() {
    return theme.heading().family().endsWith("sans-serif") ? "sans" : "serif";
  }

  /**
   * How round a card's corners are.
   *
   * @return a CSS length
   */
  public String getCardCorner() {
    return theme.corners().card();
  }

  /**
   * How round a button's corners are.
   *
   * @return a CSS length
   */
  public String getButtonCorner() {
    return theme.corners().button();
  }

  /**
   * How a button's words are set.
   *
   * @return CSS declarations
   */
  public String getButtonWords() {
    return "text-transform:%s;letter-spacing:%s;"
        .formatted(theme.button().transform(), theme.button().tracking());
  }

  /**
   * The height of a row of the band, in pixels.
   *
   * @return the height
   */
  public int getBandHeight() {
    Band band = theme.band();
    return band == null ? 0 : band.height();
  }

  /**
   * The corners of the band's cells.
   *
   * @return a CSS {@code border-radius}
   */
  public String getBandCorner() {
    Band band = theme.band();
    return band == null || !band.rounded() ? "0" : "0 0 %1$dpx %1$dpx".formatted(band.height());
  }

  /**
   * The band above the header: the color of each cell, by row.
   *
   * @return the rows, none for a theme without a band
   */
  public List<List<String>> getBand() {
    Band band = theme.band();
    return band == null
        ? List.of()
        : band.pattern().stream().map(colors -> row(colors, band.cells())).toList();
  }

  /**
   * The band under the email.
   *
   * @return the rows, none for a theme without one
   */
  public List<List<String>> getBottomBand() {
    Band band = theme.band();
    return band != null && band.bottom() ? getBand() : List.of();
  }

  private List<String> row(List<String> colors, int cells) {
    return IntStream.range(0, cells)
        .mapToObj(cell -> theme.colors().of(colors.get(cell % colors.size())))
        .toList();
  }
}
