package dev.manish.dishpatch.shared.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class ApiContractPropertiesTest {

  @Test
  void version_isKept() {
    assertThat(new ApiContractProperties("0.1.0").version()).isEqualTo("0.1.0");
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = "  ")
  void version_missing_isRejected(String version) {
    assertThatThrownBy(() -> new ApiContractProperties(version))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("dishpatch.api.version");
  }
}
