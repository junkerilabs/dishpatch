package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.manish.dishpatch.support.TestData;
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
        .isThrownBy(() -> properties(true, secret, TestData.secret("0x", 22)))
        .withMessageContaining("secret-key");
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = " ")
  void enabled_withoutSiteKey_isRefused(String site) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> properties(true, TestData.secret("0x", 32), site))
        .withMessageContaining("site-key");
  }

  @Test
  void disabled_needsNoKeys_andNoKeyIsEverPrinted() {
    assertThat(properties(false, null, null).enabled()).isFalse();
    String secretKey = TestData.secret("0x", 32);
    String siteKey = TestData.secret("0x", 22);
    assertThat(properties(true, secretKey, siteKey).toString())
        .doesNotContain(secretKey)
        .doesNotContain(siteKey);
  }

  private static TurnstileProperties properties(boolean enabled, String secret, String site) {
    return new TurnstileProperties(
        enabled, secret, false, 3, Duration.ofMinutes(15), site, false, false, false, false);
  }
}
