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
 */
@Embeddable
@Schema(description = "How a restaurant's website looks, one name from each fixed list")
public record SiteLook(
    @NotNull @Enumerated(EnumType.STRING) Theme theme,
    @NotNull @Enumerated(EnumType.STRING) Header header,
    @NotNull @Enumerated(EnumType.STRING) Top top,
    @NotNull @Enumerated(EnumType.STRING) Footer footer) {

  /** The look of every restaurant nobody picked one for yet. */
  public static final SiteLook DEFAULT =
      new SiteLook(Theme.HIMAL, Header.CLASSIC, Top.STILL_PHOTO, Footer.SIMPLE);

  /** The themes. */
  @Schema(name = "SiteTheme", enumAsRef = true)
  public enum Theme {
    HIMAL,
    CORNER,
    TABLE,
    MARQUEE,
    STACK,
    SMOKE,
    FORNO,
    COMAL,
    SAIGON,
    KAITO,
    TAMARIND,
    LANTERN,
    PANTRY,
    BAKEHOUSE,
    SPROUT,
    DETOUR,
    OLEA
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
}
