package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockStatic;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.ThumbprintUtils;
import dev.manish.dishpatch.shared.security.AccessTokenProperties.PrivateKeys;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestKeys;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;

class AccessTokenKeysTest {

  private static final AccessTokenProperties PROPERTIES =
      new AccessTokenProperties(
          "https://dishpatch.test",
          Duration.ofMinutes(15),
          List.of(TestData.secret("", 32), TestData.secret("", 32)),
          List.of(TestData.secret("", 32)),
          List.of(TestData.secret("", 32)),
          Duration.ofMinutes(5),
          Duration.ofMinutes(2),
          PrivateKeys.NONE);

  @Test
  void of_eachSecret_becomesKeyWithThumbprintId() {
    var keys = AccessTokenKeys.of(PROPERTIES, TokenAudience.CUSTOMER);

    assertThat(keys).hasSize(2).allSatisfy(key -> assertThat(key.getKeyID()).isNotBlank());
    assertThat(keys.get(0).getKeyID()).isNotEqualTo(keys.get(1).getKeyID());
  }

  @Test
  void of_privateKeyAndSecret_putsThePrivateKeyFirst() {
    var keys = AccessTokenKeys.of(withCustomerKey(TestKeys.rsa(2048)), TokenAudience.CUSTOMER);

    assertThat(keys).hasSize(3);
    assertThat(keys.getFirst()).isInstanceOf(RSAKey.class);
    assertThat(AccessTokenKeys.algorithms(keys))
        .containsExactlyInAnyOrder(JWSAlgorithm.RS256, JWSAlgorithm.HS256);
    assertThat(AccessTokenKeys.algorithms(keys.subList(0, 1))).containsExactly(JWSAlgorithm.RS256);
  }

  @ParameterizedTest
  @MethodSource
  void of_unusablePrivateKey_isReportedAsStartupErrorWithoutTheKey(String key) {
    AccessTokenProperties properties = withCustomerKey(key);

    assertThatIllegalStateException()
        .isThrownBy(() -> AccessTokenKeys.of(properties, TokenAudience.CUSTOMER))
        .withMessageContaining("PKCS#8")
        .withMessageNotContaining(key)
        .withNoCause();
  }

  static Stream<String> of_unusablePrivateKey_isReportedAsStartupErrorWithoutTheKey() {
    return Stream.of(
        "not Base64!",
        Base64.getEncoder().encodeToString("not a key".getBytes(StandardCharsets.UTF_8)),
        TestKeys.rsa(1024));
  }

  private static AccessTokenProperties withCustomerKey(String key) {
    return new AccessTokenProperties(
        PROPERTIES.issuer(),
        PROPERTIES.timeToLive(),
        PROPERTIES.customerKeys(),
        PROPERTIES.staffKeys(),
        PROPERTIES.operatorKeys(),
        PROPERTIES.operatorTimeToLive(),
        PROPERTIES.operatorPasswordStepTimeToLive(),
        new PrivateKeys(List.of(key), null, null));
  }

  @Test
  void of_thumbprintFails_isReportedAsStartupError() {
    try (MockedStatic<ThumbprintUtils> thumbprints = mockStatic(ThumbprintUtils.class)) {
      thumbprints
          .when(() -> ThumbprintUtils.compute(anyString(), any(LinkedHashMap.class)))
          .thenThrow(new JOSEException("SHA-256 unavailable"));

      assertThatIllegalStateException()
          .isThrownBy(() -> AccessTokenKeys.of(PROPERTIES, TokenAudience.STAFF))
          .withMessageContaining("key id");
    }
  }
}
