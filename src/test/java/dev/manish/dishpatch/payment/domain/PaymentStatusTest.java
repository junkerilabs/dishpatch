package dev.manish.dishpatch.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PaymentStatusTest {

  @Test
  void onlySucceededAndCanceled_areTerminal() {
    assertThat(EnumSet.allOf(PaymentStatus.class).stream().filter(PaymentStatus::isTerminal))
        .containsExactlyInAnyOrder(PaymentStatus.SUCCEEDED, PaymentStatus.CANCELED);
  }

  @ParameterizedTest
  @EnumSource(
      value = PaymentStatus.class,
      names = {"SUCCEEDED", "CANCELED"},
      mode = EnumSource.Mode.EXCLUDE)
  void openStatuses_canStillMove(PaymentStatus status) {
    assertThat(status.isTerminal()).isFalse();
  }
}
