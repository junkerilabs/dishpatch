package dev.manish.dishpatch.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MaskedContactTest {

  @Test
  void email_keepsTheFirstLetterAndTheDomain() {
    assertThat(MaskedContact.email("ana.lopez@example.com")).isEqualTo("a***@example.com");
    assertThat(MaskedContact.email("@example.com")).isEqualTo("***");
    assertThat(MaskedContact.email("not-an-email")).isEqualTo("***");
  }

  @Test
  void phone_keepsTheLastFourDigits() {
    assertThat(MaskedContact.phone("+12125550123")).isEqualTo("***0123");
    assertThat(MaskedContact.phone("0123")).isEqualTo("***");
  }
}
