package dev.manish.dishpatch.identity.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.infrastructure.SignInLockouts;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;

// The scope variables are only closed, never read, which javac's "try" lint reports.
@SuppressWarnings("try")
class FailedSignInsTest {

  private static final SignInProperties PROPERTIES =
      new SignInProperties(
          new SignInProperties.Lockout(5, Duration.ofMinutes(1), Duration.ofHours(1)),
          Duration.ofDays(30),
          Duration.ofSeconds(10),
          Duration.ofDays(30),
          Duration.ofDays(7),
          Duration.ofDays(90));

  private final SignInLockouts lockouts = mock();
  private final ApplicationEventPublisher events = mock();
  private final FailedSignIns failedSignIns =
      new FailedSignIns(
          lockouts,
          PROPERTIES,
          Clock.fixed(Instant.parse("2027-01-01T12:00:00Z"), ZoneOffset.UTC),
          events);
  private final String email = TestData.email();

  @Test
  void onWrongPassword_outsideTenant_countsNothing() {
    failedSignIns.onWrongPassword(wrongPassword(email));

    verifyNoInteractions(lockouts, events);
  }

  @Test
  void onWrongPassword_reachingTheThreshold_recordsTheLock() {
    when(lockouts.recordFailure(anyString(), any(), anyInt(), any(), any()))
        .thenReturn(Optional.of(5));

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      failedSignIns.onWrongPassword(wrongPassword(" " + email.toUpperCase(Locale.ROOT) + " "));
    }

    verify(lockouts)
        .recordFailure(
            eq(email),
            eq(Instant.parse("2027-01-01T12:00:00Z")),
            eq(5),
            eq(Duration.ofMinutes(1)),
            eq(Duration.ofHours(1)));
    verify(events)
        .publishEvent(
            new AuditEvent("ACCOUNT_LOCKED", AuditEvent.Outcome.SUCCESS, null, "email", email));
  }

  @Test
  void onSignIn_principalThatIsNotAnAccount_clearsNothing() {
    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      failedSignIns.onSignIn(
          new AuthenticationSuccessEvent(
              new TestingAuthenticationToken("someone", TestData.password())));
    }

    verifyNoInteractions(lockouts);
  }

  @Test
  void onSignIn_accountOfAnotherTenant_clearsNothing() {
    SignInUser user = user(UUID.randomUUID());

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      failedSignIns.onSignIn(new AuthenticationSuccessEvent(signedIn(user)));
    }

    verifyNoInteractions(lockouts);
  }

  @Test
  void onSignIn_accountOfTheBoundTenant_clearsItsCount() {
    UUID tenantId = UUID.randomUUID();
    SignInUser user = user(tenantId);

    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      failedSignIns.onSignIn(new AuthenticationSuccessEvent(signedIn(user)));
    }

    verify(lockouts).clear(user.getId());
  }

  private static AuthenticationFailureBadCredentialsEvent wrongPassword(String email) {
    return new AuthenticationFailureBadCredentialsEvent(
        UsernamePasswordAuthenticationToken.unauthenticated(email, TestData.password()),
        new BadCredentialsException("wrong"));
  }

  private SignInUser user(UUID tenantId) {
    return new SignInUser(
        UUID.randomUUID(), tenantId, email, "hash", true, false, true, Set.of(Role.CUSTOMER));
  }

  private static UsernamePasswordAuthenticationToken signedIn(SignInUser user) {
    return UsernamePasswordAuthenticationToken.authenticated(user, null, List.of());
  }
}
