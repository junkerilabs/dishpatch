package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.SignInLockouts;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.transaction.annotation.Transactional;

/**
 * Counts wrong passwords and clears the count after a successful sign-in, from the events Spring
 * Security publishes for each attempt. Unknown emails change nothing, and the caller sees the same
 * refusal either way.
 */
public class FailedSignIns {

  private final SignInLockouts lockouts;
  private final SignInProperties.Lockout lockout;
  private final Clock clock;

  /**
   * Tracks failed sign-ins.
   *
   * @param lockouts counts wrong passwords and clears the count
   * @param properties the lockout settings
   * @param clock the time of each attempt
   */
  public FailedSignIns(SignInLockouts lockouts, SignInProperties properties, Clock clock) {
    this.lockouts = lockouts;
    this.lockout = properties.lockout();
    this.clock = clock;
  }

  /**
   * Counts a wrong password and locks the account at the threshold.
   *
   * @param event published by the sign-in authentication manager
   */
  @EventListener
  @Transactional
  public void onWrongPassword(AuthenticationFailureBadCredentialsEvent event) {
    if (TenantContext.current().isPresent()) {
      lockouts.recordFailure(
          User.normalizeEmail(event.getAuthentication().getName()),
          clock.instant(),
          lockout.threshold(),
          lockout.firstLock(),
          lockout.maxLock());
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
    if (event.getAuthentication().getPrincipal() instanceof SignInUser user) {
      lockouts.clear(user.getId());
    }
  }
}
