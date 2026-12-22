package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.SignInLockouts;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.transaction.annotation.Transactional;

/**
 * Counts wrong passwords and clears the count after a successful sign-in, from the events Spring
 * Security publishes for each attempt. Unknown emails change nothing, and the caller sees the same
 * refusal either way.
 *
 * <p>Spring Security publishes these events on the request thread, inside the sign-in call, so the
 * tenant the request named is still bound and {@link SignInLockouts} limits each update to it.
 * Neither listener runs without a bound tenant, and clearing also checks that the account belongs
 * to that tenant.
 */
public class FailedSignIns {

  private final SignInLockouts lockouts;
  private final SignInProperties.Lockout lockout;
  private final Clock clock;
  private final ApplicationEventPublisher events;

  /**
   * Tracks failed sign-ins.
   *
   * @param lockouts counts wrong passwords and clears the count
   * @param properties the lockout settings
   * @param clock the time of each attempt
   * @param events records each lock in the audit log
   */
  public FailedSignIns(
      SignInLockouts lockouts,
      SignInProperties properties,
      Clock clock,
      ApplicationEventPublisher events) {
    this.lockouts = lockouts;
    this.events = events;
    this.lockout = properties.lockout();
    this.clock = clock;
  }

  /**
   * Counts a wrong password and locks the account at the threshold. Each lock goes in the audit
   * log. A wrong password while the account is locked is not counted, so every lock recorded is a
   * new one.
   *
   * @param event published by the sign-in authentication manager
   */
  @EventListener
  @Transactional
  public void onWrongPassword(AuthenticationFailureBadCredentialsEvent event) {
    if (TenantContext.current().isPresent()) {
      String email = User.normalizeEmail(event.getAuthentication().getName());
      lockouts
          .recordFailure(
              email, clock.instant(), lockout.threshold(), lockout.firstLock(), lockout.maxLock())
          .filter(count -> count >= lockout.threshold())
          .ifPresent(count ->
              events.publishEvent(
                  new AuditEvent(
                      "ACCOUNT_LOCKED", AuditEvent.Outcome.SUCCESS, null, "email", email)));
    }
  }

  /**
   * Clears the count and any lock once the password was right.
   *
   * @param event published by the sign-in authentication manager
   */
  @EventListener
  @Transactional
  public void onSignIn(AuthenticationSuccessEvent event) {
    if (event.getAuthentication().getPrincipal() instanceof SignInUser user
        && TenantContext.current().filter(user.getTenantId()::equals).isPresent()) {
      lockouts.clear(user.getId());
    }
  }
}
