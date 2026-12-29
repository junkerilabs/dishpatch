package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.identity.domain.RefreshToken;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.SessionsEnded;
import dev.manish.dishpatch.identity.infrastructure.RefreshTokenRepository;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class RefreshTokensTest {

  private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");

  private final RefreshTokenRepository tokens = mock();
  private final ApplicationEventPublisher events = mock();
  private final RefreshTokens refreshTokens =
      new RefreshTokens(
          tokens,
          events,
          new SignInProperties(
              new SignInProperties.Lockout(5, Duration.ofMinutes(1), Duration.ofHours(1)),
              Duration.ofDays(30),
              Duration.ofSeconds(10),
              Duration.ofDays(30),
              Duration.ofDays(7),
              Duration.ofDays(90)),
          Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void endSession_byFamilyId_revokesTheWholeSessionNow() {
    UUID familyId = UUID.randomUUID();

    refreshTokens.endSession(familyId);

    verify(tokens).revokeFamily(familyId, NOW);
  }

  /** What an outside program holds for the person ends with their sessions. */
  @Test
  void endAllSessions_revokesEachAndTellsOthers() {
    UUID userId = UUID.randomUUID();

    refreshTokens.endAllSessions(userId);

    verify(tokens).revokeAllForUser(userId, NOW);
    verify(events).publishEvent(new SessionsEnded(userId));
  }

  @Test
  void startSession_staffFamilyCapsAtSevenDaysAndCustomerAtThirty() {
    refreshTokens.startSession(user(Role.MANAGER), SessionKind.BROWSER);
    refreshTokens.startSession(user(Role.CUSTOMER), SessionKind.BROWSER);

    ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.captor();
    verify(tokens, org.mockito.Mockito.times(2)).save(saved.capture());
    assertThat(saved.getAllValues().get(0).getFamilyExpiresAt())
        .isEqualTo(NOW.plus(Duration.ofDays(7)));
    assertThat(saved.getAllValues().get(1).getFamilyExpiresAt())
        .isEqualTo(NOW.plus(Duration.ofDays(30)));
  }

  @ParameterizedTest
  @EnumSource(names = {"MANAGER", "CUSTOMER"})
  void startSession_appFamilyCapsAtNinetyDays_whoeverSignsIn(Role role) {
    var issued = refreshTokens.startSession(user(role), SessionKind.APP);

    ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.captor();
    verify(tokens).save(saved.capture());
    assertThat(saved.getValue().getFamilyExpiresAt()).isEqualTo(NOW.plus(Duration.ofDays(90)));
    // A month without opening the app signs it out.
    assertThat(issued.expiresAt()).isEqualTo(NOW.plus(Duration.ofDays(30)));
  }

  @ParameterizedTest
  @EnumSource
  void tokenOfOneKind_isUnknownToTheOther(SessionKind kind) {
    SessionKind other = kind == SessionKind.APP ? SessionKind.BROWSER : SessionKind.APP;
    String value = refreshTokens.startSession(user(Role.STAFF), kind).value();

    assertThat(refreshTokens.rotate(value, other)).isEmpty();
    refreshTokens.endSession(value, other);

    verify(tokens, never()).findLockedByTokenHash(any());
    verify(tokens, never()).revokeFamily(any(), any());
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
