package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class TurnstilePropertiesTest {

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = " ")
  void enabled_withoutSecretKey_isRefused(String secret) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> properties(true, secret, "site"))
        .withMessageContaining("secret-key");
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = " ")
  void enabled_withoutSiteKey_isRefused(String site) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> properties(true, "secret", site))
        .withMessageContaining("site-key");
  }

  @Test
  void disabled_needsNoKeys_andNoKeyIsEverPrinted() {
    assertThat(properties(false, null, null).enabled()).isFalse();
    assertThat(properties(true, "secret-value", "site-value").toString())
        .doesNotContain("secret-value")
        .doesNotContain("site-value");
  }

  private static TurnstileProperties properties(boolean enabled, String secret, String site) {
    return new TurnstileProperties(enabled, secret, false, 3, Duration.ofMinutes(15), site);
  }
}
