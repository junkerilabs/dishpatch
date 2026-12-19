package dev.manish.dishpatch.shared.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.error.DomainException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class IntegrationProviderTest {

  @Test
  void stripe_namesItsSettingsAndSecrets() {
    assertThat(IntegrationProvider.STRIPE.settingNames()).containsExactly("publishableKey");
    assertThat(IntegrationProvider.STRIPE.secretNames())
        .containsExactlyInAnyOrder("secretKey", "webhookSecret");
  }

  @ParameterizedTest
  @ValueSource(strings = {"pk_test_aaaaaaaaaaaa", "pk_live_bbbbbbbbbbbb"})
  void checkSetting_publishableKeyInForm_passes(String key) {
    assertThatCode(() -> IntegrationProvider.STRIPE.checkSetting("publishableKey", key))
        .doesNotThrowAnyException();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "sk_not_publishable", "pk_test_short", "pk_test_aaaaaaaaaaaa!"})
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

  private static void assertInvalid(Runnable call) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(IntegrationErrorCode.INTEGRATION_SETTING_INVALID));
  }
}
