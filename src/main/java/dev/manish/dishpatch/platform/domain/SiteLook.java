package dev.manish.dishpatch.platform.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.validation.constraints.NotNull;

/**
 * How a restaurant's website looks: one name from each fixed list. Platform operators pick it, not
 * the restaurant (KAN-311). The enums are the one agreed list of names; the storefront and the
 * console read them from the OpenAPI document.
 *
 * @param theme the theme
 * @param header the header's layout
 * @param top the layout of the top of the home page
 * @param footer the footer's layout
 * @param menu the menu page's layout; the theme's own when it is left out, and never {@code null}
 *     once made
 */
@Embeddable
@Schema(description = "How a restaurant's website looks, one name from each fixed list")
public record SiteLook(
    @NotNull @Enumerated(EnumType.STRING) Theme theme,
    @NotNull @Enumerated(EnumType.STRING) Header header,
    @NotNull @Enumerated(EnumType.STRING) Top top,
    @NotNull @Enumerated(EnumType.STRING) Footer footer,
    @Schema(description = "The theme's own when a request leaves it out. Every answer has it")
        @Enumerated(EnumType.STRING)
        Menu menu) {

  /** The look of every restaurant nobody picked one for yet. */
  public static final SiteLook DEFAULT =
      new SiteLook(Theme.HIMAL, Header.CLASSIC, Top.STILL_PHOTO, Footer.SIMPLE, null);

  /**
   * Fills in the menu page's layout from the theme, also for a look saved before the layout was
   * kept.
   */
  public SiteLook {
    if (menu == null && theme != null) {
      menu = theme.menu;
    }
  }

  /** The themes, each with the menu page's layout it was drawn with. */
  @Schema(name = "SiteTheme", enumAsRef = true)
  public enum Theme {
    HIMAL(Menu.PHOTO_GRID),
    CORNER(Menu.SIDE_CATEGORIES),
    TABLE(Menu.PRINTED_MENU),
    MARQUEE(Menu.CARDS_WITH_CART),
    STACK(Menu.PHOTO_GRID),
    SMOKE(Menu.SIDE_CATEGORIES),
    FORNO(Menu.PHOTO_GRID),
    COMAL(Menu.CARDS_WITH_CART),
    SAIGON(Menu.PHOTO_GRID),
    KAITO(Menu.PRINTED_MENU),
    TAMARIND(Menu.SIDE_CATEGORIES),
    LANTERN(Menu.SIDE_CATEGORIES),
    PANTRY(Menu.CARDS_WITH_CART),
    BAKEHOUSE(Menu.PHOTO_GRID),
    SPROUT(Menu.CARDS_WITH_CART),
    DETOUR(Menu.SIDE_CATEGORIES),
    OLEA(Menu.CARDS_WITH_CART),
    TIFFIN(Menu.CARDS_WITH_CART),
    DUM(Menu.SIDE_CATEGORIES),
    CHOWK(Menu.PHOTO_GRID);

    private final Menu menu;

    Theme(Menu menu) {
      this.menu = menu;
    }
  }

  /** The headers. */
  @Schema(name = "SiteHeader", enumAsRef = true)
  public enum Header {
    CLASSIC,
    CENTERED,
    INFO_STRIP,
    MINIMAL,
    FLOATING,
    OVER_PHOTO
  }

  /** The tops of the home page. */
  @Schema(name = "SiteTop", enumAsRef = true)
  public enum Top {
    STILL_PHOTO,
    CHANGING_PHOTOS,
    SILENT_VIDEO
  }

  /** The footers. */
  @Schema(name = "SiteFooter", enumAsRef = true)
  public enum Footer {
    SIMPLE,
    COLUMNS,
    BIG_NAME,
    ORDER_BUTTON
  }

  /** The layouts of the menu page. */
  @Schema(name = "SiteMenu", enumAsRef = true)
  public enum Menu {
    /** Cards two across, with the cart in a column at the side. */
    CARDS_WITH_CART,
    /** Large photo tiles, with the order in a bar at the bottom. */
    PHOTO_GRID,
    /** Categories in a column at the left, items as rows and the cart at the right. */
    SIDE_CATEGORIES,
    /** Two columns of names and prices like a paper menu, with the order in a bar at the bottom. */
    PRINTED_MENU
  }
}
