package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class StaffDiscountTest {

  @ParameterizedTest
  @CsvSource({"PERCENT, 0", "PERCENT, 100.01", "AMOUNT, 0", "AMOUNT, -1"})
  void valueOutOfRange_isRefused(StaffDiscount.Unit unit, BigDecimal value) {
    assertThatIllegalArgumentException().isThrownBy(() -> new StaffDiscount(unit, value));
  }

  @Test
  void amount_mayBeAboveOneHundred() {
    assertThat(new StaffDiscount(StaffDiscount.Unit.AMOUNT, new BigDecimal("250")).value())
        .isEqualByComparingTo("250");
  }
}
