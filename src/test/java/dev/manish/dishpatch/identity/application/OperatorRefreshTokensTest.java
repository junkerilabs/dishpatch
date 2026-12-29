package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.identity.domain.OperatorAuditEvent;
import dev.manish.dishpatch.identity.domain.OperatorRefreshToken;
import dev.manish.dishpatch.identity.infrastructure.OperatorRefreshTokenRepository;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class OperatorRefreshTokensTest {

  private static final Instant NOW = Instant.parse("2026-12-20T12:00:00Z");

  private final OperatorRefreshTokenRepository tokens = mock();
  private final ApplicationEventPublisher events = mock();
  private final OperatorRefreshTokens sessions =
      new OperatorRefreshTokens(
          tokens,
          events,
          new OperatorSignInProperties(
              new SignInProperties.Lockout(3, Duration.ofMinutes(5), Duration.ofHours(24)),
              Duration.ofHours(8),
              Duration.ofHours(12)),
          new SignInProperties(
              new SignInProperties.Lockout(5, Duration.ofMinutes(1), Duration.ofHours(1)),
              Duration.ofDays(30),
              Duration.ofSeconds(10),
              Duration.ofDays(30),
              Duration.ofDays(7),
              Duration.ofDays(90)),
          Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void startSession_storesAnEightHourToken() {
    UUID operatorId = UUID.randomUUID();

    assertThat(sessions.startSession(operatorId).expiresAt()).isEqualTo(NOW.plusSeconds(8 * 3600));
    verify(tokens).save(any(OperatorRefreshToken.class));
  }

  @Test
  void startSession_familyCapsAtTwelveHours() {
    sessions.startSession(UUID.randomUUID());

    ArgumentCaptor<OperatorRefreshToken> saved = ArgumentCaptor.captor();
    verify(tokens).save(saved.capture());
    assertThat(saved.getValue().getFamilyExpiresAt()).isEqualTo(NOW.plus(Duration.ofHours(12)));
    assertThat(saved.getValue().getExpiresAt()).isEqualTo(NOW.plus(Duration.ofHours(8)));
  }

  @Test
  void reusedToken_endsTheSessionAndIsAuditedForTheOperator() {
    UUID operatorId = UUID.randomUUID();
    UUID familyId = UUID.randomUUID();
    OperatorRefreshToken used =
        new OperatorRefreshToken(
            operatorId,
            familyId,
            TestData.hex(64),
            NOW.plusSeconds(60),
            NOW.plusSeconds(60),
            true,
            NOW);
    used.markUsed(NOW.minusSeconds(60));
    given(tokens.findLockedByTokenHash(any())).willReturn(Optional.of(used));

    assertThat(sessions.rotate(TestData.secret("", 43))).isEmpty();

    verify(tokens).revokeFamily(familyId, NOW);
    ArgumentCaptor<OperatorAuditEvent> event = ArgumentCaptor.captor();
    verify(events).publishEvent(event.capture());
    assertThat(event.getValue().operatorId()).isEqualTo(operatorId);
    assertThat(event.getValue().event().action()).isEqualTo("REFRESH_TOKEN_REUSED");
  }

  @Test
  void endSession_byTokenOrFamily_revokesTheFamily() {
    UUID familyId = UUID.randomUUID();
    given(tokens.findLockedByTokenHash(any()))
        .willReturn(
            Optional.of(
                new OperatorRefreshToken(
                    UUID.randomUUID(),
                    familyId,
                    TestData.hex(64),
                    NOW.plusSeconds(60),
                    NOW.plusSeconds(60),
                    true,
                    NOW)));

    sessions.endSession(TestData.secret("", 43));
    sessions.endSession(familyId);

    verify(tokens, org.mockito.Mockito.times(2)).revokeFamily(familyId, NOW);
  }
}
