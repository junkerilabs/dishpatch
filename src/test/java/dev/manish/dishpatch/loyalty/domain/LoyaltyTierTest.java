package dev.manish.dishpatch.loyalty.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.support.TestData;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LoyaltyTierTest {

  private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");

  @Test
  void create_isActiveAndStripsTheName() {
    String name = TestData.title();

    LoyaltyTier tier =
        LoyaltyTier.create("  %s ".formatted(name), 100, new BigDecimal("1.50"), null);

    assertThat(tier.getName()).isEqualTo(name);
    assertThat(tier.getMinPoints()).isEqualTo(100);
    assertThat(tier.getEarnMultiplier()).isEqualByComparingTo("1.5");
    assertThat(tier.getBenefits()).isEmpty();
    assertThat(tier.isActive()).isTrue();
    assertThat(tier.isArchived()).isFalse();
  }

  @Test
  void update_replacesEveryDetail() {
    LoyaltyTier tier = LoyaltyTier.create(TestData.title(), 100, BigDecimal.ONE, null);
    String name = TestData.title();

    tier.update(name, 500, new BigDecimal("2.00"), "Free drink", false);

    assertThat(tier.getName()).isEqualTo(name);
    assertThat(tier.getMinPoints()).isEqualTo(500);
    assertThat(tier.getEarnMultiplier()).isEqualByComparingTo("2");
    assertThat(tier.getBenefits()).contains("Free drink");
    assertThat(tier.isActive()).isFalse();
  }

  @ParameterizedTest
  @CsvSource({"-1, 1.00", "0, 0.99", "0, 10.01"})
  void createAndUpdate_outOfRange_areRefused(int minPoints, BigDecimal multiplier) {
    LoyaltyTier tier = LoyaltyTier.create(TestData.title(), 0, BigDecimal.ONE, null);

    assertThatThrownBy(() -> LoyaltyTier.create(TestData.title(), minPoints, multiplier, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> tier.update(TestData.title(), minPoints, multiplier, null, true))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void archive_keepsTheFirstTimeAndRefusesLaterChanges() {
    LoyaltyTier tier = LoyaltyTier.create(TestData.title(), 0, BigDecimal.ONE, null);

    tier.archive(NOW);
    tier.archive(NOW.plusSeconds(60));

    assertThat(tier.getArchivedAt()).contains(NOW);
    assertThatThrownBy(() -> tier.update(TestData.title(), 0, BigDecimal.ONE, null, true))
        .isInstanceOf(IllegalStateException.class);
  }
}
