package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorAuditEvent;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.OperatorLockouts;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.security.AuditEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

/**
 * The break-glass reset of an operator's authenticator (KAN-243), run from the {@code
 * reset-operator-authenticator} command on the server. It is for an operator, possibly the only
 * one, who lost both their authenticator and their recovery codes, when no other operator can reset
 * it through the API. Running it needs shell access to the host, which is the safeguard.
 *
 * <p>It does what the API's reset does, and also clears the operator's lockout, so they can sign in
 * and set up a new authenticator at once. Until they do, their password alone sets one up, so they
 * sign in straight away.
 */
public class OperatorAuthenticatorReset {

  /** The audit action of a break-glass reset; it raises an operator security alert. */
  public static final String ACTION = "OPERATOR_TOTP_RESET_BREAK_GLASS";

  private final OperatorRepository operators;
  private final OperatorAuthenticators authenticators;
  private final OperatorRefreshTokens sessions;
  private final OperatorLockouts lockouts;
  private final ApplicationEventPublisher events;

  /**
   * Creates the use case.
   *
   * @param operators the operator table
   * @param authenticators removes the authenticator and recovery codes
   * @param sessions ends the operator's sessions
   * @param lockouts clears the operator's lockout
   * @param events where the audit event is published
   */
  public OperatorAuthenticatorReset(
      OperatorRepository operators,
      OperatorAuthenticators authenticators,
      OperatorRefreshTokens sessions,
      OperatorLockouts lockouts,
      ApplicationEventPublisher events) {
    this.operators = operators;
    this.authenticators = authenticators;
    this.sessions = sessions;
    this.lockouts = lockouts;
    this.events = events;
  }

  /**
   * Resets an operator's authenticator, ends their sessions and clears their lockout, under the
   * operator's row lock like the API's reset.
   *
   * @param email the operator's email, in any case
   * @return what was done
   * @throws IllegalStateException when no operator has the email; nothing is changed
   */
  @Transactional
  public Result reset(String email) {
    Operator operator =
        operators
            .findLockedByEmail(User.normalizeEmail(email))
            .orElseThrow(() ->
                new IllegalStateException(
                    """
                    No platform operator has the email in dishpatch.operator-reset.email; \
                    nothing was changed\
                    """));
    boolean hadAuthenticator = authenticators.reset(operator.getId());
    sessions.endAllSessions(operator.getId());
    boolean wasLocked = lockouts.clear(operator.getId()) > 0;
    events.publishEvent(
        new OperatorAuditEvent(
            new AuditEvent(
                ACTION, AuditEvent.Outcome.SUCCESS, null, "operator", operator.getId().toString()),
            null));
    return new Result(operator, hadAuthenticator, wasLocked);
  }

  /**
   * What a break-glass reset did.
   *
   * @param operator the operator
   * @param hadAuthenticator whether an authenticator was removed
   * @param wasLocked whether a lockout or a count of wrong attempts was cleared
   */
  public record Result(Operator operator, boolean hadAuthenticator, boolean wasLocked) {}
}
