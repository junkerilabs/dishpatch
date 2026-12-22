package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class ProcessingFeeTest {

  @Test
  void rate_isFromZeroUpToButNotIncludingOne() {
    assertThat(new ProcessingFee(BigDecimal.ZERO, Money.of("0.00", "USD")).rate()).isZero();
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new ProcessingFee(BigDecimal.ONE, Money.of("0.30", "USD")));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new ProcessingFee(new BigDecimal("-0.01"), Money.of("0.30", "USD")));
  }

  @Test
  void fixedFee_cannotBeNegative() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new ProcessingFee(new BigDecimal("0.029"), Money.of("-0.30", "USD")));
  }
}
