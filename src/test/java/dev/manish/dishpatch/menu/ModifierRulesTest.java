package dev.manish.dishpatch.menu;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ModifierRulesTest {

  @ParameterizedTest(name = "min {0}, max {1}, offered {2} -> {3}")
  @CsvSource(
      nullValues = "none",
      value = {
        "0, none, 0, true",
        "1, 1, 3, true",
        "2, none, 3, true",
        "3, 3, 3, true",
        "4, none, 3, false",
        "0, 4, 3, false",
        "2, 1, 3, false",
        "-1, none, 3, false"
      })
  void canBeMet_checksMinMaxAndChoicesOffered(int min, Integer max, int offered, boolean expected) {
    assertThat(ModifierRules.canBeMet(min, max, offered)).isEqualTo(expected);
  }

  @ParameterizedTest(name = "min {0}, max {1}, picked {2} -> {3}")
  @CsvSource(
      nullValues = "none",
      value = {
        "0, none, 0, true",
        "1, 2, 0, false",
        "1, 2, 2, true",
        "1, 2, 3, false",
        "1, none, 9, true"
      })
  void allows_checksThePickAgainstTheLimits(int min, Integer max, int picked, boolean expected) {
    assertThat(ModifierRules.allows(min, max, picked)).isEqualTo(expected);
  }
}
