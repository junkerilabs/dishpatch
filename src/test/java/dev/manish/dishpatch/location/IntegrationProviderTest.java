package dev.manish.dishpatch.location;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.TestData;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class IntegrationProviderTest {

  private static final IntegrationProvider DOORDASH = IntegrationProvider.DOORDASH;

  @Test
  void acceptsSetting_onlyItsOwnInTheirForm() {
    assertThat(DOORDASH.acceptsSetting("developerId", UUID.randomUUID().toString())).isTrue();
    assertThat(DOORDASH.acceptsSetting("developerId", "has spaces in it")).isFalse();
    assertThat(DOORDASH.acceptsSetting("developerId", null)).isFalse();
    assertThat(DOORDASH.acceptsSetting("publishableKey", "abcdefgh")).isFalse();
    assertThat(DOORDASH.acceptsSetting(null, "abcdefgh")).isFalse();
  }

  @Test
  void acceptsSecret_signingSecretOfAtLeastThirtyTwoBytes() {
    assertThat(DOORDASH.acceptsSecret("signingSecret", TestData.secret("", 43))).isTrue();
    assertThat(DOORDASH.acceptsSecret("signingSecret", TestData.secret("", 42))).isFalse();
    assertThat(DOORDASH.acceptsSecret("signingSecret", TestData.secret("+/", 43))).isFalse();
  }

  @ParameterizedTest
  @CsvSource({
    "43, '', true",
    "43, =, true",
    "44, '', true",
    "46, ==, true",
    "45, '', false",
    "44, =, false",
    "42, ==, false"
  })
  void acceptsSecret_signingSecretThatDecodes(int length, String padding, boolean accepted) {
    assertThat(DOORDASH.acceptsSecret("signingSecret", TestData.secret("", length) + padding))
        .isEqualTo(accepted);
  }

  @Test
  void acceptsSecret_webhookValueHardToGuess() {
    assertThat(DOORDASH.acceptsSecret("webhookAuthorization", TestData.secret("Basic ", 32)))
        .isTrue();
    assertThat(DOORDASH.acceptsSecret("webhookAuthorization", TestData.secret("", 32))).isTrue();
    assertThat(DOORDASH.acceptsSecret("webhookAuthorization", TestData.secret("", 31))).isFalse();
    assertThat(DOORDASH.acceptsSecret("webhookAuthorization", TestData.secret("é", 40))).isFalse();
  }

  /** The API reads a bearer value as its own access token and refuses the webhook before that. */
  @ParameterizedTest
  @ValueSource(strings = {"Bearer ", "bearer ", "BEARER ", "bearer-", "Bearer"})
  void acceptsSecret_bearerWebhookValue_isRefused(String scheme) {
    assertThat(DOORDASH.acceptsSecret("webhookAuthorization", TestData.secret(scheme, 40)))
        .isFalse();
  }
}
