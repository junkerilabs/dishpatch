package dev.manish.dishpatch.menu.application;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.error.DomainException;
import org.junit.jupiter.api.Test;

/** The menu caps (KAN-267): room under the cap, a clear refusal at it. */
class MenuLimitsTest {

  @Test
  void requireRoom_underTheCap_allowsAnother() {
    assertThatCode(() -> MenuLimits.requireCategoryRoom(MenuLimits.MAX_CATEGORIES - 1))
        .doesNotThrowAnyException();
    assertThatCode(() -> MenuLimits.requireItemRoom(MenuLimits.MAX_ITEMS - 1))
        .doesNotThrowAnyException();
    assertThatCode(() -> MenuLimits.requireModifierGroupRoom(MenuLimits.MAX_MODIFIER_GROUPS - 1))
        .doesNotThrowAnyException();
  }

  @Test
  void requireRoom_atTheCap_refusesWithMenuLimitReached() {
    assertThatThrownBy(() -> MenuLimits.requireCategoryRoom(MenuLimits.MAX_CATEGORIES))
        .isInstanceOfSatisfying(
            DomainException.class,
            error ->
                org.assertj.core.api.Assertions.assertThat(error.code())
                    .isEqualTo(MenuErrorCode.MENU_LIMIT_REACHED));
    assertThatThrownBy(() -> MenuLimits.requireItemRoom(MenuLimits.MAX_ITEMS + 1))
        .isInstanceOf(DomainException.class);
    assertThatThrownBy(() -> MenuLimits.requireModifierGroupRoom(MenuLimits.MAX_MODIFIER_GROUPS))
        .isInstanceOf(DomainException.class);
  }
}
