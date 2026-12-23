package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockStatic;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.ThumbprintUtils;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.api.Test;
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
          Duration.ofMinutes(2));

  @Test
  void of_eachSecret_becomesKeyWithThumbprintId() {
    var keys = AccessTokenKeys.of(PROPERTIES, TokenAudience.CUSTOMER);

    assertThat(keys).hasSize(2).allSatisfy(key -> assertThat(key.getKeyID()).isNotBlank());
    assertThat(keys.get(0).getKeyID()).isNotEqualTo(keys.get(1).getKeyID());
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
