package dev.manish.dishpatch.shared.validation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class PhoneValidatorTest {

  private final PhoneValidator validator = new PhoneValidator();

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"+14155550100", "+442079460958", "+9779851234567"})
  void isValid_e164NumberOrNull_isTrue(String value) {
    assertThat(validator.isValid(value, null)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "4155550100",
        "+1 415 555 0100",
        "(415) 555-0100",
        "+1415555010",
        "+10005550100",
        "call me"
      })
  void isValid_otherForms_isFalse(String value) {
    assertThat(validator.isValid(value, null)).isFalse();
  }
}
