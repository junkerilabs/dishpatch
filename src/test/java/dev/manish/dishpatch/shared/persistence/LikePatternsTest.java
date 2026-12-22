package dev.manish.dishpatch.shared.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LikePatternsTest {

  @Test
  void containing_escapesWildcardsAndLowersTheCase() {
    assertThat(LikePatterns.containing(" 50%_Off\\ ")).isEqualTo("%50\\%\\_off\\\\%");
  }

  @Test
  void containing_nothingToSearchFor_isNull() {
    assertThat(LikePatterns.containing(null)).isNull();
    assertThat(LikePatterns.containing("  ")).isNull();
  }
}
