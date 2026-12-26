package dev.manish.dishpatch.platform.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.math.BigDecimal;
import java.util.Currency;
import org.junit.jupiter.api.Test;

class PlanTest {

  private static final Currency USD = Currency.getInstance("USD");
  private static final Currency JPY = Currency.getInstance("JPY");

  @Test
  void terms_setThePriceToTheCurrencysScaleAndTrimTheName() {
    Plan.Terms terms = new Plan.Terms("  Starter ", new BigDecimal("49"), USD, 14);

    assertThat(terms.name()).isEqualTo("Starter");
    assertThat(terms.price()).isEqualByComparingTo("49.00");
    assertThat(terms.price().scale()).isEqualTo(2);
    assertThat(new Plan.Terms("Yen", new BigDecimal("500.0"), JPY, 0).price().scale()).isZero();
  }

  @Test
  void terms_badPart_isRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new Plan.Terms(" ", BigDecimal.ONE, USD, 0));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new Plan.Terms("x".repeat(81), BigDecimal.ONE, USD, 0));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new Plan.Terms("A", new BigDecimal("-1"), USD, 0));
    assertThatIllegalArgumentException().isThrownBy(() -> new Plan.Terms("A", null, USD, 0));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new Plan.Terms("A", new BigDecimal("1.005"), USD, 0));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new Plan.Terms("A", BigDecimal.ONE, USD, 366));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new Plan.Terms("A", BigDecimal.ONE, USD, -1));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new Plan.Terms(null, BigDecimal.ONE, USD, 0));
    assertThatIllegalArgumentException()
        .isThrownBy(
            () -> new Plan.Terms("A", new BigDecimal("1.234"), Currency.getInstance("KWD"), 0))
        .withMessageContaining("at most 2 decimals");
  }

  @Test
  void plan_changesTermsAndOffer() {
    Plan plan = new Plan("starter", new Plan.Terms("Starter", BigDecimal.TEN, USD, 0), true);
    assertThat(plan.isActive()).isTrue();
    assertThat(plan.getCode()).isEqualTo("starter");

    plan.change(new Plan.Terms("Growth", BigDecimal.ONE, USD, 7));
    plan.offer(false);

    assertThat(plan.getTerms().name()).isEqualTo("Growth");
    assertThat(plan.getTerms().trialDays()).isEqualTo(7);
    assertThat(plan.isActive()).isFalse();
    assertThat(plan.waivesDishpatchFee()).isTrue();
  }
}
