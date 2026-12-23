package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.identity.domain.RefreshToken;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.infrastructure.RefreshTokenRepository;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class RefreshTokensTest {

  private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");

  private final RefreshTokenRepository tokens = mock();
  private final RefreshTokens refreshTokens =
      new RefreshTokens(
          tokens,
          mock(ApplicationEventPublisher.class),
          new SignInProperties(
              new SignInProperties.Lockout(5, Duration.ofMinutes(1), Duration.ofHours(1)),
              Duration.ofDays(30),
              Duration.ofSeconds(10),
              Duration.ofDays(30),
              Duration.ofDays(7)),
          Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void endSession_byFamilyId_revokesTheWholeSessionNow() {
    UUID familyId = UUID.randomUUID();

    refreshTokens.endSession(familyId);

    verify(tokens).revokeFamily(familyId, NOW);
  }

  @Test
  void startSession_staffFamilyCapsAtSevenDaysAndCustomerAtThirty() {
    refreshTokens.startSession(user(Role.MANAGER));
    refreshTokens.startSession(user(Role.CUSTOMER));

    ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.captor();
    verify(tokens, org.mockito.Mockito.times(2)).save(saved.capture());
    assertThat(saved.getAllValues().get(0).getFamilyExpiresAt())
        .isEqualTo(NOW.plus(Duration.ofDays(7)));
    assertThat(saved.getAllValues().get(1).getFamilyExpiresAt())
        .isEqualTo(NOW.plus(Duration.ofDays(30)));
  }

  private static SignInUser user(Role role) {
    return new SignInUser(
        UUID.randomUUID(),
        UUID.randomUUID(),
        TestData.email(),
        "hash",
        true,
        false,
        true,
        Set.of(role));
  }

  @Test
  void issuedRefreshToken_toString_leavesTheValueOut() {
    String value = TestData.secret("", 43);

    assertThat(new RefreshTokens.IssuedRefreshToken(value, NOW).toString())
        .isEqualTo("IssuedRefreshToken[expiresAt=2026-12-19T12:00:00Z]")
        .doesNotContain(value);
  }
}
