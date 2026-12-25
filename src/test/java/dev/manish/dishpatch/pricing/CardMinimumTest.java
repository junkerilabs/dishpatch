package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.Money;
import java.util.Currency;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The smallest card charge follows the currency (KAN-279). */
class CardMinimumTest {

  @ParameterizedTest
  @CsvSource({"USD, 0.50", "CAD, 0.50", "EUR, 0.50", "GBP, 0.30", "MXN, 10.00", "HUF, 175.00"})
  void of_currency_isStripesMinimum(String currency, String minimum) {
    assertThat(CardMinimum.of(Currency.getInstance(currency)))
        .isEqualTo(Money.of(minimum, currency));
  }
}
