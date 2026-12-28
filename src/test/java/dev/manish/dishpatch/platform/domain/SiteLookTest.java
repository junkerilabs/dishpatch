package dev.manish.dishpatch.platform.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.platform.domain.SiteLook.Footer;
import dev.manish.dishpatch.platform.domain.SiteLook.Header;
import dev.manish.dishpatch.platform.domain.SiteLook.Menu;
import dev.manish.dishpatch.platform.domain.SiteLook.Theme;
import dev.manish.dishpatch.platform.domain.SiteLook.Top;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The menu page's layout that comes with each theme (KAN-343). */
class SiteLookTest {

  @ParameterizedTest
  @CsvSource({
    "MARQUEE, CARDS_WITH_CART",
    "PANTRY, CARDS_WITH_CART",
    "COMAL, CARDS_WITH_CART",
    "SPROUT, CARDS_WITH_CART",
    "OLEA, CARDS_WITH_CART",
    "TIFFIN, CARDS_WITH_CART",
    "STACK, PHOTO_GRID",
    "FORNO, PHOTO_GRID",
    "BAKEHOUSE, PHOTO_GRID",
    "HIMAL, PHOTO_GRID",
    "SAIGON, PHOTO_GRID",
    "CHOWK, PHOTO_GRID",
    "CORNER, SIDE_CATEGORIES",
    "LANTERN, SIDE_CATEGORIES",
    "TAMARIND, SIDE_CATEGORIES",
    "SMOKE, SIDE_CATEGORIES",
    "DETOUR, SIDE_CATEGORIES",
    "DUM, SIDE_CATEGORIES",
    "TABLE, PRINTED_MENU",
    "KAITO, PRINTED_MENU"
  })
  void menu_leftOut_isTheThemesOwn(Theme theme, Menu menu) {
    assertThat(look(theme, null).menu()).isEqualTo(menu);
  }

  @Test
  void menu_picked_isKeptWhateverTheTheme() {
    assertThat(look(Theme.TABLE, Menu.PHOTO_GRID).menu()).isEqualTo(Menu.PHOTO_GRID);
  }

  @Test
  void menu_withoutTheme_staysEmpty_soValidationNamesTheTheme() {
    assertThat(look(null, null).menu()).isNull();
  }

  private static SiteLook look(Theme theme, Menu menu) {
    return new SiteLook(theme, Header.CLASSIC, Top.STILL_PHOTO, Footer.SIMPLE, menu);
  }
}
