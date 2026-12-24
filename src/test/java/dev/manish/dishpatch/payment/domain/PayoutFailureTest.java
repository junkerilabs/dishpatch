package dev.manish.dishpatch.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PayoutFailureTest {

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "account_closed, is closed",
    "account_frozen, is frozen",
    "bank_account_restricted, is frozen",
    "bank_ownership_changed, changed owner",
    "invalid_account_number, routing numbers",
    "no_account, routing numbers",
    "incorrect_account_holder_name, do not match",
    "unsupported_card, cannot receive",
    "a_code_stripe_adds_later, Ask your bank why"
  })
  void explain_saysWhatHappened_andWhatToDo(String code, String expected) {
    assertThat(PayoutFailure.explain(code)).contains(expected).endsWith(".").doesNotContain(code);
  }
}
