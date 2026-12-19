package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.Mockito.mockStatic;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class OpaqueTokensTest {

  @Test
  void generate_isUrlSafeAndDifferentEachTime() {
    String first = OpaqueTokens.generate();

    assertThat(first).hasSize(43).matches("[A-Za-z0-9_-]+").isNotEqualTo(OpaqueTokens.generate());
  }

  @Test
  void hash_isTheLowerCaseHexSha256() {
    assertThat(OpaqueTokens.hash("abc"))
        .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
  }

  @Test
  void hash_withoutSha256_failsLoudly() {
    try (MockedStatic<MessageDigest> digests = mockStatic(MessageDigest.class)) {
      digests
          .when(() -> MessageDigest.getInstance("SHA-256"))
          .thenThrow(new NoSuchAlgorithmException("SHA-256"));

      assertThatIllegalStateException().isThrownBy(() -> OpaqueTokens.hash("abc"));
    }
  }
}
