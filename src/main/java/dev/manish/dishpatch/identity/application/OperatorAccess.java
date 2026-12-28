package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.OperatorAccessSessions;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorAccessSession;
import dev.manish.dishpatch.identity.domain.OperatorAuditEvent;
import dev.manish.dishpatch.identity.domain.OperatorSignedOut;
import dev.manish.dishpatch.identity.infrastructure.OperatorAccessSessionRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.IssuedAccessToken;
import dev.manish.dishpatch.shared.security.OperatorAccessGrant;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * An operator works inside one restaurant for up to an hour (KAN-349), with the restaurant's own
 * endpoints and under their own name.
 *
 * <p>The access token carries the owner's role, because the handlers ask for a role of the
 * restaurant's staff, and the operator's own. What it opens is decided by the operator's role and a
 * list in the security configuration, which every other endpoint is missing from. The session row
 * is read on each request, so the access ends at once when the operator leaves, signs out of the
 * console, is disabled or gets another role, and when the restaurant is suspended or archived.
 *
 * <p>Starting and leaving go to the restaurant's own audit log, which the console's activity log
 * includes, so the owner sees who was there, when and why.
 */
public class OperatorAccess implements OperatorAccessSessions {

  /** How long a session lasts. */
  public static final Duration LENGTH = Duration.ofHours(1);

  /** The restaurant role whose handlers an operator reaches, as far as the list lets them. */
  private static final String TENANT_ROLE = "OWNER";

  private static final String STARTED = "OPERATOR_ACCESS_STARTED";
  private static final String ENDED = "OPERATOR_ACCESS_ENDED";

  private final OperatorAccessSessionRepository sessions;
  private final OperatorRepository operators;
  private final OperatorSignInService signIns;
  private final AccessTokenIssuer accessTokens;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param sessions the session table
   * @param operators the operator table
   * @param signIns checks an operator's authenticator code
   * @param accessTokens signs the access tokens
   * @param events where audit events are published
   * @param transactions ends each restaurant's session in a transaction of its own
   * @param clock the time sessions start and end
   */
  public OperatorAccess(
      OperatorAccessSessionRepository sessions,
      OperatorRepository operators,
      OperatorSignInService signIns,
      AccessTokenIssuer accessTokens,
      ApplicationEventPublisher events,
      TransactionTemplate transactions,
      Clock clock) {
    this.sessions = sessions;
    this.operators = operators;
    this.signIns = signIns;
    this.accessTokens = accessTokens;
    this.events = events;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * Lets an operator into the bound restaurant for {@link #LENGTH}. An earlier session of theirs
   * there ends.
   *
   * @param operatorId the operator
   * @param reason why, which the owner reads in their audit log
   * @param codeEnteredAt when the operator last entered an authenticator code
   * @return the token to use on the restaurant's endpoints
   */
  @Transactional
  public IssuedAccessToken start(UUID operatorId, String reason, Instant codeEnteredAt) {
    UUID tenantId = TenantContext.require();
    Instant now = clock.instant();
    sessions.findOpen(operatorId, now).stream()
        .filter(open -> open.getTenantId().equals(tenantId))
        .forEach(open -> end(open, "Started again"));
    OperatorAccessSession session =
        sessions.saveAndFlush(new OperatorAccessSession(operatorId, tenantId, now.plus(LENGTH)));
    audit(STARTED, session, reason);
    return token(operators.findById(operatorId).orElseThrow(), session, codeEnteredAt);
  }

  /**
   * Checks a fresh authenticator code of an operator inside the bound restaurant, which refunds,
   * cancels and deletes there need. The session still ends when it would have.
   *
   * @param operatorId the operator
   * @param sessionId their session
   * @param code the code from the app
   * @return a token that shows the code was just entered
   * @throws DomainException with {@code INVALID_SECOND_FACTOR_CODE} for a wrong or reused code, or
   *     {@code OPERATOR_ACCESS_ENDED} when the session ended meanwhile
   */
  public IssuedAccessToken stepUp(UUID operatorId, UUID sessionId, String code) {
    Operator operator = signIns.checkFreshCode(operatorId, code);
    Instant now = clock.instant();
    OperatorAccessSession session =
        sessions
            .findByIdAndOperatorIdAndTenantId(sessionId, operatorId, TenantContext.require())
            .filter(found -> found.isOpen(now))
            .orElseThrow(() ->
                new DomainException(
                    IdentityErrorCode.OPERATOR_ACCESS_ENDED,
                    "Your access to this restaurant ended. Start it again in the console."));
    return token(operator, session, now);
  }

  /**
   * Ends an operator's session because they left the bound restaurant.
   *
   * @param operatorId the operator
   * @param sessionId their session
   */
  @Transactional
  public void leave(UUID operatorId, UUID sessionId) {
    sessions
        .findByIdAndOperatorIdAndTenantId(sessionId, operatorId, TenantContext.require())
        .ifPresent(session -> end(session, "Left the restaurant"));
  }

  /**
   * Ends an operator's sessions in every restaurant when they sign out of the console.
   *
   * @param event who signed out
   */
  @EventListener
  public void onSignedOut(OperatorSignedOut event) {
    sessions.findOpen(event.operatorId(), clock.instant()).forEach(this::endWithSignOut);
  }

  @Override
  @Transactional
  public void endAllIn(UUID tenantId) {
    sessions.endAllIn(tenantId, clock.instant());
  }

  // The scope variable is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  private void endWithSignOut(OperatorAccessSession session) {
    // The restaurant is bound before its transaction starts, so the entry goes to its own log.
    try (TenantContext.Scope scope = TenantContext.open(session.getTenantId())) {
      transactions.executeWithoutResult(status -> end(session, "Signed out of the console"));
    }
  }

  private void end(OperatorAccessSession session, String how) {
    if (sessions.end(session.getId(), clock.instant()) == 1) {
      audit(ENDED, session, how);
    }
  }

  private IssuedAccessToken token(
      Operator operator, OperatorAccessSession session, Instant codeEnteredAt) {
    List<String> roles =
        Stream.concat(operator.getRole().tokenRoles().stream(), Stream.of(TENANT_ROLE)).toList();
    return accessTokens.issueForOperatorAccess(
        operator.getId(),
        session.getTenantId(),
        roles,
        new OperatorAccessGrant(
            session.getId(), codeEnteredAt, session.getExpiresAt(), operator.getTokenVersion()));
  }

  private void audit(String action, OperatorAccessSession session, String detail) {
    events.publishEvent(
        new OperatorAuditEvent(
            new AuditEvent(
                action,
                AuditEvent.Outcome.SUCCESS,
                session.getOperatorId(),
                "operator_access",
                session.getId().toString(),
                session.getTenantId(),
                detail),
            session.getOperatorId()));
  }
}
