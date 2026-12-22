package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class UserSearchTest {

  @Test
  void pattern_escapesWildcardsAndLowerCases() {
    assertThat(new UserSearch(null, null, "Ana_50%\\", null).pattern())
        .isEqualTo("%ana\\_50\\%\\\\%");
  }

  @Test
  void pattern_withoutText_isNull() {
    assertThat(new UserSearch(null, null, null, null).pattern()).isNull();
    assertThat(new UserSearch(null, null, "  ", null).pattern()).isNull();
  }
}
