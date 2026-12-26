package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.pricing.DishpatchFee.NoFee;
import dev.manish.dishpatch.shared.Money;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DishpatchFeeTest {

  private static final Money ZERO = Money.of("0.00", "USD");

  @Test
  void aWaivedFee_isZero_becauseOfThePlan() {
    assertThat(DishpatchFee.of(Money.of("1.00", "USD")).waived())
        .isEqualTo(DishpatchFee.none(NoFee.WAIVED, ZERO));
  }

  @ParameterizedTest
  @EnumSource(NoFee.class)
  void anOrderThatOwesNoFeeAnyway_keepsItsReason(NoFee reason) {
    DishpatchFee none = DishpatchFee.none(reason, ZERO);

    assertThat(none.waived()).isEqualTo(none);
  }
}
