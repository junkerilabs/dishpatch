package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.identity.domain.OperatorAccessSession;
import dev.manish.dishpatch.identity.infrastructure.DeviceRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorAccessSessionRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

/** When the token of an operator inside a restaurant stops working (KAN-349, KAN-406). */
class TokenVersionsTest {

  private static final Instant NOW = Instant.parse("2027-03-15T12:00:00Z");
  private static final long VERSION = 2;

  private final OperatorRepository operators = mock(OperatorRepository.class);
  private final OperatorAccessSessionRepository sessions =
      mock(OperatorAccessSessionRepository.class);
  private final TokenVersions versions =
      new TokenVersions(
          mock(UserRepository.class),
          operators,
          sessions,
          mock(DeviceRepository.class),
          Clock.fixed(NOW, ZoneOffset.UTC));
  private final UUID operatorId = UUID.randomUUID();
  private final UUID tenantId = UUID.randomUUID();
  private final UUID sessionId = UUID.randomUUID();

  @Test
  void openSession_ofAnUnchangedOperator_isCurrent() {
    sessionEnds(NOW.plusSeconds(1));
    given(operators.findActiveTokenVersion(operatorId)).willReturn(Optional.of(VERSION));

    assertThat(versions.isCurrentInsideRestaurant(token(sessionId))).isTrue();
  }

  @Test
  void endedSession_orChangedOperator_isNotCurrent() {
    given(operators.findActiveTokenVersion(operatorId)).willReturn(Optional.of(VERSION));
    sessionEnds(NOW.minusSeconds(1));
    assertThat(versions.isCurrentInsideRestaurant(token(sessionId))).isFalse();

    sessionEnds(NOW.plusSeconds(1));
    given(operators.findActiveTokenVersion(operatorId)).willReturn(Optional.of(VERSION + 1));
    assertThat(versions.isCurrentInsideRestaurant(token(sessionId))).isFalse();
  }

  @Test
  void tokenWithoutSession_isNotCurrent() {
    assertThat(versions.isCurrentInsideRestaurant(token(null))).isFalse();

    verifyNoInteractions(sessions, operators);
  }

  private void sessionEnds(Instant at) {
    given(sessions.findByIdAndOperatorIdAndTenantId(sessionId, operatorId, tenantId))
        .willReturn(Optional.of(new OperatorAccessSession(operatorId, tenantId, at)));
  }

  private Jwt token(UUID session) {
    Jwt.Builder token =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .subject(operatorId.toString())
            .audience(List.of(TokenAudience.OPERATOR_ACCESS.claimValue()))
            .claim(AccessTokenIssuer.TENANT_CLAIM, tenantId.toString())
            .claim(AccessTokenIssuer.TOKEN_VERSION_CLAIM, VERSION);
    if (session != null) {
      token.claim(AccessTokenIssuer.ACCESS_SESSION_CLAIM, session.toString());
    }
    return token.build();
  }
}
