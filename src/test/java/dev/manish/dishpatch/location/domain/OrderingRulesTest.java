package dev.manish.dishpatch.location.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.pricing.Fulfillment;
import java.math.BigDecimal;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class OrderingRulesTest {

  private static final BigDecimal ZERO = BigDecimal.ZERO;
  private static final OrderingRules RULES =
      new OrderingRules(ZERO, ZERO, ZERO, ZERO, null, null, 30, 15, 45, 30, true, true);

  @Test
  void forHere_takesAsLongAsPickup_andIsNotForCustomersToOrder() {
    assertThat(RULES.preparation(Fulfillment.FOR_HERE)).isEqualTo(Duration.ofMinutes(15));
    assertThat(RULES.preparation(Fulfillment.PICKUP)).isEqualTo(Duration.ofMinutes(15));
    assertThat(RULES.preparation(Fulfillment.DELIVERY)).isEqualTo(Duration.ofMinutes(45));
    assertThat(RULES.offers(Fulfillment.FOR_HERE)).isFalse();
    assertThat(RULES.offers(Fulfillment.PICKUP)).isTrue();
  }
}
