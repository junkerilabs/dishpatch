package dev.manish.dishpatch.shared.validation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PhoneNumbersTest {

  @ParameterizedTest
  @ValueSource(
      strings = {"(215) 555-0142", "215.555.0142", "2155550142", "1-215-555-0142", "+12155550142"})
  void e164_anyWriting_isOneForm(String written) {
    assertThat(PhoneNumbers.e164(written)).contains("+12155550142");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "555-0142", "none", "[.", "0", "12"})
  void e164_noNumber_isEmpty(String written) {
    assertThat(PhoneNumbers.e164(written)).isEmpty();
  }
}
