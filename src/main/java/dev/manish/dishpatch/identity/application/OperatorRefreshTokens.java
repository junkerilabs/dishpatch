package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.application.RefreshTokens.IssuedRefreshToken;
import dev.manish.dishpatch.identity.application.RefreshTokens.Rotation;
import dev.manish.dishpatch.identity.domain.OperatorAuditEvent;
import dev.manish.dishpatch.identity.domain.OperatorRefreshToken;
import dev.manish.dishpatch.identity.infrastructure.OperatorRefreshTokenRepository;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

/** Platform operators' sessions (KAN-155), rotated exactly like tenant users' sessions. */
public class OperatorRefreshTokens {

  private static final Logger LOG = LoggerFactory.getLogger(OperatorRefreshTokens.class);

  private final TokenFamilies families;
  private final OperatorRefreshTokenRepository tokens;
  private final Clock clock;

  /**
   * Operator sessions.
   *
   * @param tokens the operator refresh token table
   * @param events where a reused token is reported for the platform audit log
   * @param properties how long an operator session lasts
   * @param signIn the reuse grace window, shared with tenant users
   * @param clock the time tokens are issued and checked
   */
  public OperatorRefreshTokens(
      OperatorRefreshTokenRepository tokens,
      ApplicationEventPublisher events,
      OperatorSignInProperties properties,
      SignInProperties signIn,
      Clock clock) {
    this.tokens = tokens;
    this.clock = clock;
    this.families =
        new TokenFamilies(
            new TokenFamilies.Store() {
              @Override
              public Optional<OperatorRefreshToken> findLocked(String tokenHash) {
                return tokens.findLockedByTokenHash(tokenHash);
              }

              @Override
              public void save(
                  UUID operatorId, UUID familyId, String tokenHash, Instant expiresAt) {
                // Only this code starts sessions, and only after both steps, so a family's first
                // token passed them. Later tokens keep what the family started with: a family
                // started by older code, which writes no mark, never gains one (KAN-244).
                boolean secondStepPassed =
                    !tokens.existsByFamilyId(familyId)
                        || tokens.existsByFamilyIdAndSecondStepPassedTrue(familyId);
                tokens.save(
                    new OperatorRefreshToken(
                        operatorId, familyId, tokenHash, expiresAt, secondStepPassed));
              }

              @Override
              public void revokeFamily(UUID familyId, Instant now) {
                tokens.revokeFamily(familyId, now);
              }
            },
            properties.refreshTokenTimeToLive(),
            signIn.refreshTokenReuseGrace(),
            clock,
            (operatorId, familyId) -> {
              LOG.warn(
                  "Operator refresh token reused; ended session {} of operator {}",
                  familyId,
                  operatorId);
              events.publishEvent(
                  new OperatorAuditEvent(
                      new AuditEvent(
                          "REFRESH_TOKEN_REUSED",
                          AuditEvent.Outcome.DENIED,
                          null,
                          "operator",
                          operatorId.toString()),
                      operatorId));
            });
  }

  /**
   * Starts a session for an operator who just signed in.
   *
   * @param operatorId the operator
   * @return the token value for the cookie and when it expires
   */
  @Transactional
  public IssuedRefreshToken startSession(UUID operatorId) {
    return families.start(operatorId);
  }

  /**
   * Exchanges a token for the next one in its family.
   *
   * @param value the token value from the cookie
   * @return the next token and whose session it is, or empty when the token is unknown, expired,
   *     revoked, or was reused
   */
  @Transactional
  public Optional<Rotation> rotate(String value) {
    return families.rotate(value);
  }

  /**
   * Whether a session was started after both sign-in steps (KAN-244).
   *
   * @param familyId the session
   * @return false for sessions started by code from before the second step
   */
  @Transactional(readOnly = true)
  public boolean passedSecondStep(UUID familyId) {
    return tokens.existsByFamilyIdAndSecondStepPassedTrue(familyId);
  }

  /**
   * When a session started, which is when its operator entered their authenticator code.
   *
   * @param familyId the session
   * @return the start, or empty for an unknown session
   */
  @Transactional(readOnly = true)
  public Optional<Instant> startedAt(UUID familyId) {
    return tokens.findStartOfFamily(familyId);
  }

  /**
   * Ends the session a token belongs to; an unknown token is ignored.
   *
   * @param value the token value from the cookie
   */
  @Transactional
  public void endSession(String value) {
    families.end(value);
  }

  /**
   * Ends a session.
   *
   * @param familyId the session
   */
  @Transactional
  public void endSession(UUID familyId) {
    families.end(familyId);
  }

  /**
   * Ends every session of an operator, such as when their authenticator is reset.
   *
   * @param operatorId the operator
   */
  @Transactional
  public void endAllSessions(UUID operatorId) {
    tokens.revokeAllForOperator(operatorId, clock.instant());
  }
}
