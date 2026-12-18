package dev.manish.dishpatch.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.math.BigDecimal;
import java.util.Currency;
import org.junit.jupiter.api.Test;

class MoneyTest {

  private static final Currency USD = Currency.getInstance("USD");

  @Test
  void of_fewerDecimalsThanCurrency_padsToCurrencyScale() {
    Money money = Money.of("12.5", "USD");

    assertThat(money.amount()).isEqualByComparingTo("12.50");
    assertThat(money.amount().scale()).isEqualTo(2);
    assertThat(money.amount().toPlainString()).isEqualTo("12.50");
  }

  @Test
  void of_trailingZerosBeyondCurrencyScale_dropsThem() {
    assertThat(Money.of("12.5000", "USD").amount().toPlainString()).isEqualTo("12.50");
  }

  @Test
  void of_exponentForm_isHeldAsPlainAmount() {
    assertThat(Money.of("1E+3", "USD").amount().toPlainString()).isEqualTo("1000.00");
  }

  @Test
  void of_currencyWithoutMinorUnit_usesScaleZero() {
    assertThat(Money.of("500", "JPY").amount().toPlainString()).isEqualTo("500");
  }

  @Test
  void of_negativeAmount_isAllowed() {
    assertThat(Money.of("-3.10", "USD").amount().toPlainString()).isEqualTo("-3.10");
  }

  @Test
  void of_moreDecimalsThanCurrency_isRefusedInsteadOfRounded() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> Money.of("12.505", "USD"))
        .withMessageContaining("12.505")
        .withMessageContaining("USD");
  }

  @Test
  void of_currencyWithoutFixedDecimals_isRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> Money.of("1", "XXX"))
        .withMessageContaining("XXX");
  }

  @Test
  void constructor_nullParts_areRefused() {
    assertThatNullPointerException().isThrownBy(() -> new Money(null, USD));
    assertThatNullPointerException().isThrownBy(() -> new Money(BigDecimal.ONE, null));
  }

  @Test
  void equals_sameAmountWrittenDifferently_isEqual() {
    assertThat(Money.of("12.5", "USD")).isEqualTo(Money.of("12.50", "USD"));
  }
}
