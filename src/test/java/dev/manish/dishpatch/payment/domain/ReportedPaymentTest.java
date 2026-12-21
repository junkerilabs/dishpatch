package dev.manish.dishpatch.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.Money;
import org.junit.jupiter.api.Test;

class ReportedPaymentTest {

  @Test
  void minorUnits_followTheCurrencysDecimals() {
    assertThat(ReportedPayment.minorUnits(Money.of("12.50", "USD"))).isEqualTo(1250);
    assertThat(ReportedPayment.minorUnits(Money.of("1200", "JPY"))).isEqualTo(1200);
    assertThat(ReportedPayment.minorUnits(Money.of("1.234", "KWD"))).isEqualTo(1234);
  }
}
