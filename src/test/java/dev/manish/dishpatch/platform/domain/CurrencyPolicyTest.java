package dev.manish.dishpatch.platform.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.util.Currency;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class CurrencyPolicyTest {

  @ParameterizedTest
  @CsvSource({"USD, 2", "EUR, 2", "JPY, 0", "XAU, 0"})
  void priceScale_allowedCurrency_isItsDecimals(String code, int scale) {
    assertThat(CurrencyPolicy.priceScale(Currency.getInstance(code))).isEqualTo(scale);
  }

  @ParameterizedTest
  @ValueSource(strings = {"KWD", "BHD", "OMR"})
  void priceScale_threeDecimalCurrency_isRefused(String code) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> CurrencyPolicy.priceScale(Currency.getInstance(code)))
        .withMessageContaining("at most 2 decimals");
  }

  @Test
  void priceScale_noCurrency_isRefused() {
    assertThatNullPointerException().isThrownBy(() -> CurrencyPolicy.priceScale(null));
  }
}
