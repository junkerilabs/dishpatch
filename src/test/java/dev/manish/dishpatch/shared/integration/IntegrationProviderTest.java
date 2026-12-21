package dev.manish.dishpatch.shared.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.TestData;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;

class IntegrationProviderTest {

  @Test
  void stripe_namesItsSettingsAndSecrets() {
    assertThat(IntegrationProvider.STRIPE.settingNames()).containsExactly("publishableKey");
    assertThat(IntegrationProvider.STRIPE.secretNames())
        .containsExactlyInAnyOrder("secretKey", "webhookSecret");
  }

  static Stream<String> publishableKeys() {
    return Stream.of(TestData.secret("pk_test_", 24), TestData.secret("pk_live_", 10));
  }

  static Stream<String> keysOutOfForm() {
    return Stream.of(
        "",
        TestData.secret("sk_test_", 24),
        TestData.secret("pk_test_", 9),
        "%s!".formatted(TestData.secret("pk_test_", 24)));
  }

  @ParameterizedTest
  @MethodSource("publishableKeys")
  void checkSetting_publishableKeyInForm_passes(String key) {
    assertThatCode(() -> IntegrationProvider.STRIPE.checkSetting("publishableKey", key))
        .doesNotThrowAnyException();
  }

  @ParameterizedTest
  @NullSource
  @MethodSource("keysOutOfForm")
  void checkSetting_valueOutOfForm_isRefused(String key) {
    assertInvalid(() -> IntegrationProvider.STRIPE.checkSetting("publishableKey", key));
  }

  @Test
  void checkSetting_unknownName_isRefused() {
    assertInvalid(() -> IntegrationProvider.STRIPE.checkSetting("accountId", "acct_123"));
  }

  @Test
  void checkSecretName_knowsOnlyTheProvidersSecrets() {
    assertThatCode(() -> IntegrationProvider.STRIPE.checkSecretName("secretKey"))
        .doesNotThrowAnyException();
    assertInvalid(() -> IntegrationProvider.STRIPE.checkSecretName("password"));
  }

  @Test
  void missingName_isRefusedLikeAnUnknownOne() {
    assertInvalid(() -> IntegrationProvider.STRIPE.checkSetting(null, "pk_test_x"));
    assertInvalid(() -> IntegrationProvider.STRIPE.checkSecretName(null));
  }

  private static void assertInvalid(Runnable call) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(IntegrationErrorCode.INTEGRATION_SETTING_INVALID));
  }
}
