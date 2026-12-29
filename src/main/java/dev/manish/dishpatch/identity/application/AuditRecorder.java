package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.ActorType;
import dev.manish.dishpatch.identity.domain.AuditEntry;
import dev.manish.dishpatch.identity.domain.AuditEntry.RequestDetails;
import dev.manish.dishpatch.identity.domain.OperatorAuditEvent;
import dev.manish.dishpatch.identity.domain.PlatformAuditEntry;
import dev.manish.dishpatch.identity.domain.RefreshTokenReused;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.AuditEntryRepository;
import dev.manish.dishpatch.identity.infrastructure.PlatformAuditEntryRepository;
import dev.manish.dishpatch.shared.logging.LogFields;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.AuditEvent.Outcome;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import java.util.UUID;
import org.aopalliance.intercept.MethodInvocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.event.AbstractAuthenticationFailureEvent;
import org.springframework.security.authentication.event.AuthenticationFailureDisabledEvent;
import org.springframework.security.authentication.event.AuthenticationFailureLockedEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.authorization.event.AuthorizationDeniedEvent;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Writes the security audit log (KAN-176). Listeners run synchronously, so an entry for an action
 * inside a transaction is written in that transaction and kept exactly when the action is.
 *
 * <p>Sources: {@link AuditEvent}s published by any module (and by {@code User} for password, role
 * and status changes), Spring Security's sign-in success and failure events for password sign-ins,
 * refused requests and method calls by a signed-in caller, and reused refresh tokens. Anonymous
 * refusals are left out: every request without a token to a protected path is one, and anyone could
 * fill the log with them. An operator's action on a tenant goes to that tenant's log, marked as an
 * operator's; an operator's action outside any tenant goes to the platform log (KAN-154). What a
 * scheduled job does is marked as the system's (KAN-163). Nothing else is written outside a tenant.
 */
public class AuditRecorder {

  private static final Logger LOG = LoggerFactory.getLogger(AuditRecorder.class);
  private static final AuthenticationTrustResolver TRUST = new AuthenticationTrustResolverImpl();
  private static final int MAX_TARGET_ID = 254;
  private static final String OPERATOR_AUTHORITY = "ROLE_OPERATOR";

  private final AuditEntryRepository entries;
  private final PlatformAuditEntryRepository platformEntries;
  private final AuditFloodGuard floodGuard = new AuditFloodGuard();

  /**
   * Creates the recorder.
   *
   * @param entries the tenants' audit table
   * @param platformEntries the platform's audit table
   */
  public AuditRecorder(AuditEntryRepository entries, PlatformAuditEntryRepository platformEntries) {
    this.entries = entries;
    this.platformEntries = platformEntries;
  }

  /**
   * Records an action a module reported.
   *
   * @param event what happened
   */
  @EventListener
  @Transactional
  public void onAuditEvent(AuditEvent event) {
    record(event, event.actorId() != null ? event.actorId() : currentActor().orElse(null));
  }

  /**
   * Records an operator's sign-in or session event in the platform log, or, when it names the
   * restaurant it happened in and that one is bound, in the restaurant's own (KAN-349). The
   * console's activity log reads both.
   *
   * @param event what happened, and to which operator
   */
  @EventListener
  @Transactional
  public void onOperatorAuditEvent(OperatorAuditEvent event) {
    if (event.event().tenantId() != null
        && TenantContext.current().filter(event.event().tenantId()::equals).isPresent()) {
      entries.save(
          new AuditEntry(event.event(), event.operatorId(), ActorType.OPERATOR, requestDetails()));
      return;
    }
    platformEntries.save(
        new PlatformAuditEntry(
            event.event(), event.operatorId(), ActorType.OPERATOR, requestDetails()));
  }

  /**
   * Records a password sign-in. Sign-ins with an access token are not recorded: they happen on
   * every request.
   *
   * @param event published by the sign-in authentication manager
   */
  @EventListener
  @Transactional
  public void onSignIn(AuthenticationSuccessEvent event) {
    if (event.getAuthentication().getPrincipal() instanceof SignInUser user) {
      record(AuditEvent.onUser("SIGN_IN_SUCCEEDED", user.getId()), user.getId());
    }
  }

  /**
   * Records a refused password sign-in under the email it named, which may belong to no account.
   *
   * @param event published by the sign-in authentication manager
   */
  @EventListener
  @Transactional
  public void onSignInFailed(AbstractAuthenticationFailureEvent event) {
    if (!(event.getAuthentication() instanceof UsernamePasswordAuthenticationToken attempt)) {
      return;
    }
    String action =
        switch (event) {
          case AuthenticationFailureLockedEvent locked -> "SIGN_IN_WHILE_LOCKED";
          case AuthenticationFailureDisabledEvent disabled -> "SIGN_IN_WHILE_DISABLED";
          default -> "SIGN_IN_FAILED";
        };
    String email = User.normalizeEmail(attempt.getName());
    // A flood of failures for one address, locked or not, is capped (KAN-252); the first entries
    // still show the attack.
    if (!floodGuard.allow(action + ":" + email)) {
      return;
    }
    record(
        new AuditEvent(action, Outcome.FAILURE, null, "email", fit(email.isEmpty() ? "-" : email)),
        null);
  }

  /**
   * Records a request or method call refused to a signed-in caller.
   *
   * @param event published by Spring Security's authorization managers
   */
  @EventListener
  @Transactional
  public void onDenied(AuthorizationDeniedEvent<?> event) {
    Authentication caller = event.getAuthentication().get();
    if (caller == null || TRUST.isAnonymous(caller) || !caller.isAuthenticated()) {
      return;
    }
    // Repeated denials by one caller are capped (KAN-252), so they cannot fill the log.
    if (!floodGuard.allow("ACCESS_DENIED:" + caller.getName())) {
      return;
    }
    Target target = describe(event.getSource());
    record(
        new AuditEvent("ACCESS_DENIED", Outcome.DENIED, null, target.type(), fit(target.id())),
        parseUserId(caller.getName()).orElse(null));
  }

  /**
   * Records a reused refresh token, which ended the session it belonged to.
   *
   * @param event published by the refresh token service
   */
  @EventListener
  @Transactional
  public void onRefreshTokenReused(RefreshTokenReused event) {
    record(
        new AuditEvent(
            "REFRESH_TOKEN_REUSED", Outcome.DENIED, null, "user", event.userId().toString()),
        null);
  }

  /**
   * Appends one entry in the current tenant, with the request's details.
   *
   * @param event what happened
   * @param actorId who did it, or {@code null}
   */
  private void record(AuditEvent event, UUID actorId) {
    ActorType actorType = actorType(actorId);
    if (TenantContext.current().isPresent()) {
      entries.save(new AuditEntry(event, actorId, actorType, requestDetails()));
    } else if (actorType == ActorType.OPERATOR || actorType == ActorType.SYSTEM) {
      platformEntries.save(new PlatformAuditEntry(event, actorId, actorType, requestDetails()));
    } else {
      LOG.debug("Audit event {} outside a tenant is not recorded", event.action());
    }
  }

  // Only a device's token has its audience. Only an operator's tokens carry this role: on the
  // platform routes, and inside one restaurant.
  private static ActorType actorType(UUID actorId) {
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    // A person whose PIN a device just checked acts as themselves, although the device asked.
    if (caller != null
        && TokenAudience.DEVICE.isFor(caller)
        && (actorId == null || caller.getName().equals(actorId.toString()))) {
      return ActorType.DEVICE;
    }
    boolean operator =
        caller != null
            && caller.getAuthorities().stream()
                .anyMatch(authority -> OPERATOR_AUTHORITY.equals(authority.getAuthority()));
    if (operator) {
      return ActorType.OPERATOR;
    }
    // A job has neither a caller nor a request, and names nobody; an anonymous request has the
    // request.
    return actorId == null && caller == null && RequestContextHolder.getRequestAttributes() == null
        ? ActorType.SYSTEM
        : ActorType.USER;
  }

  /**
   * The signed-in caller, when their name is a user id.
   *
   * @return the caller's user id, or empty when nobody is signed in
   */
  private static Optional<UUID> currentActor() {
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    if (caller == null || TRUST.isAnonymous(caller) || !caller.isAuthenticated()) {
      return Optional.empty();
    }
    return parseUserId(caller.getName());
  }

  /**
   * Reads a principal name as a user id. Access tokens name the user by id.
   *
   * @param name the principal name
   * @return the id, or empty when the name is not one
   */
  private static Optional<UUID> parseUserId(String name) {
    try {
      return Optional.of(UUID.fromString(name));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  /**
   * The current request's address, user agent and id.
   *
   * @return the details, or none outside a request
   */
  private static RequestDetails requestDetails() {
    String requestId = MDC.get(LogFields.REQUEST_ID);
    if (RequestContextHolder.getRequestAttributes()
        instanceof ServletRequestAttributes attributes) {
      HttpServletRequest request = attributes.getRequest();
      return new RequestDetails(
          request.getRemoteAddr(),
          request.getHeader(HttpHeaders.USER_AGENT),
          requestId,
          currentDevice().orElse(null));
    }
    return new RequestDetails(null, null, requestId);
  }

  /**
   * The paired device the caller is, or entered their PIN on.
   *
   * @return the device id, or empty
   */
  private static Optional<UUID> currentDevice() {
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    if (caller == null || !(caller.getPrincipal() instanceof Jwt token)) {
      return Optional.empty();
    }
    return TokenAudience.DEVICE.isFor(token)
        ? parseUserId(token.getSubject())
        : Optional.ofNullable(token.getClaimAsString(AccessTokenIssuer.DEVICE_CLAIM))
            .map(UUID::fromString);
  }

  /**
   * Names what was refused, without request bodies or arguments.
   *
   * @param source the request or method invocation the decision was about
   * @return the target
   */
  private static Target describe(Object source) {
    if (source instanceof HttpServletRequest request) {
      return new Target("request", request.getMethod() + " " + request.getRequestURI());
    }
    if (source instanceof MethodInvocation invocation) {
      return new Target(
          "method",
          invocation.getMethod().getDeclaringClass().getSimpleName()
              + "."
              + invocation.getMethod().getName());
    }
    return new Target("other", source.getClass().getSimpleName());
  }

  /**
   * Cuts a target id to the column's size. A sign-in request or a path can be longer.
   *
   * @param id the target id
   * @return the id as stored
   */
  private static String fit(String id) {
    return id.length() <= MAX_TARGET_ID ? id : id.substring(0, MAX_TARGET_ID);
  }

  /**
   * What a refused request or call was aimed at.
   *
   * @param type {@code request}, {@code method} or {@code other}
   * @param id the method and path, or the class and method name
   */
  private record Target(String type, String id) {}
}
