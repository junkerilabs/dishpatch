package dev.manish.dishpatch.printing.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ReceiptFormatsTest {

  @ParameterizedTest
  @CsvSource({
    "12.5, USD, $12.50",
    "1234.56, USD, '$1,234.56'",
    "8.50, EUR, €8.50",
    "1200, JPY, '¥1,200'"
  })
  void money_amountInItsCurrency_usesTheCurrencyScale(
      BigDecimal amount, String currency, String expected) {
    assertThat(ReceiptFormats.money(amount, Currency.getInstance(currency), Locale.US))
        .isEqualTo(expected);
  }

  @Test
  void money_negativeAmount_keepsTheSign() {
    assertThat(
            ReceiptFormats.money(new BigDecimal("-2.00"), Currency.getInstance("USD"), Locale.US))
        .isEqualTo("-$2.00");
  }

  @Test
  void money_moreDecimalsThanTheCurrency_isRefusedRatherThanRounded() {
    Currency usd = Currency.getInstance("USD");

    assertThatExceptionOfType(ArithmeticException.class)
        .isThrownBy(() -> ReceiptFormats.money(new BigDecimal("1.005"), usd, Locale.US));
  }
}
