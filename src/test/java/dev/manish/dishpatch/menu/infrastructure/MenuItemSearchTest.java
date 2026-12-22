package dev.manish.dishpatch.menu.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MenuItemSearchTest {

  @Test
  void prefixQuery_matchesTheStartOfEveryWord_inLowerCase() {
    assertThat(MenuItemSearch.prefixQuery("Chick  Tikka")).contains("chick:* & tikka:*");
    assertThat(MenuItemSearch.prefixQuery("crème brûlée")).contains("crème:* & brûlée:*");
    assertThat(MenuItemSearch.prefixQuery("7up")).contains("7up:*");
  }

  @Test
  void prefixQuery_dropsEverythingButLettersAndDigits() {
    assertThat(MenuItemSearch.prefixQuery("it's ' | & ! ( ) :* <-> \\\\ \"x\""))
        .contains("it:* & s:* & x:*");
  }

  @Test
  void prefixQuery_ofTextWithoutWords_isEmpty() {
    assertThat(MenuItemSearch.prefixQuery("  ")).isEmpty();
    assertThat(MenuItemSearch.prefixQuery("&|!():*'")).isEmpty();
  }
}
