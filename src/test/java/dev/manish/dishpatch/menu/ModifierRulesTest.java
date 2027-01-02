package dev.manish.dishpatch.menu;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ModifierRulesTest {

  @ParameterizedTest(name = "min {0}, max {1}, offered {2}, repeatable {3} -> {4}")
  @CsvSource(
      nullValues = "none",
      value = {
        "0, none, 0, false, true",
        "1, 1, 3, false, true",
        "2, none, 3, false, true",
        "3, 3, 3, false, true",
        "4, none, 3, false, false",
        "0, 4, 3, false, false",
        "2, 1, 3, false, false",
        "-1, none, 3, false, false",
        "0, 4, 3, true, true",
        "4, none, 3, true, false",
        "0, 4, 0, true, false"
      })
  void canBeMet_checksMinMaxAndChoicesOffered(
      int min, Integer max, int offered, boolean repeatable, boolean expected) {
    assertThat(ModifierRules.canBeMet(min, max, offered, repeatable)).isEqualTo(expected);
  }

  @ParameterizedTest(name = "min {0}, max {1}, picked {2} -> {3}")
  @CsvSource(
      nullValues = "none",
      value = {
        "0, none, 0, true",
        "1, 2, 0, false",
        "1, 2, 2, true",
        "1, 2, 3, false",
        "1, none, 9, true",
        "0, none, 50, true",
        "0, none, 51, false"
      })
  void allows_checksThePickAgainstTheLimits(int min, Integer max, int picked, boolean expected) {
    assertThat(ModifierRules.allows(min, max, picked)).isEqualTo(expected);
  }
}
