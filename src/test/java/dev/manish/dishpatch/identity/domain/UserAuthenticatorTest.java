package dev.manish.dishpatch.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UserAuthenticatorTest {

  private static final Instant START = Instant.parse("2026-12-26T12:00:00Z");

  private final UserAuthenticator authenticator =
      new UserAuthenticator(UUID.randomUUID(), "first", START);

  @Test
  void newSecret_waitsTenMinutesForItsFirstCode() {
    assertThat(authenticator.isPending(START.plusSeconds(599))).isTrue();
    assertThat(authenticator.isPending(START.plusSeconds(600))).isFalse();

    authenticator.confirm(START.plusSeconds(60));

    assertThat(authenticator.isPending(START.plusSeconds(60))).isFalse();
    assertThat(authenticator.isConfirmed()).isTrue();
  }

  @Test
  void use_acceptsOnlyLaterSteps() {
    assertThat(authenticator.use(10)).isTrue();
    assertThat(authenticator.use(10)).isFalse();
    assertThat(authenticator.use(9)).isFalse();
    assertThat(authenticator.use(11)).isTrue();
  }

  @Test
  void restart_forgetsUsedCodes_andIsRefusedOnceConfirmed() {
    authenticator.use(10);

    authenticator.restart("second", START.plusSeconds(700));

    assertThat(authenticator.getSecretCiphertext()).isEqualTo("second");
    assertThat(authenticator.isPending(START.plusSeconds(700))).isTrue();
    assertThat(authenticator.use(10)).isTrue();
    authenticator.confirm(START.plusSeconds(701));
    assertThatIllegalStateException().isThrownBy(() -> authenticator.restart("third", START));
  }
}
