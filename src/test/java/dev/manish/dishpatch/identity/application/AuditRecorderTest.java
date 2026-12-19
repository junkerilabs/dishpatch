package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.identity.domain.AuditEntry;
import dev.manish.dishpatch.identity.infrastructure.AuditEntryRepository;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.event.AuthorizationDeniedEvent;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

// The scope variables are only closed, never read, which javac's "try" lint reports.
@SuppressWarnings("try")
class AuditRecorderTest {

  private final AuditEntryRepository entries = mock();
  private final AuditRecorder recorder = new AuditRecorder(entries);

  @Test
  void onAuditEvent_outsideTenant_isNotRecorded() {
    recorder.onAuditEvent(AuditEvent.onUser("PASSWORD_CHANGED", UUID.randomUUID()));

    verifyNoInteractions(entries);
  }

  @Test
  void onSignInFailed_notPasswordAttempt_isNotRecorded() {
    Authentication other = new TestingAuthenticationToken("someone", "secret");

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onSignInFailed(
          new AuthenticationFailureBadCredentialsEvent(other, new BadCredentialsException("no")));
    }

    verifyNoInteractions(entries);
  }

  @Test
  void onDenied_callerNamedByEmailOnAnUnknownSource_isRecordedWithoutActorOrRequest() {
    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onDenied(denied(staff("staff@pasta.test"), "report"));
    }

    AuditEntry entry = saved();
    assertThat(entry.getActorId()).isEmpty();
    assertThat(entry.getTargetType()).contains("other");
    assertThat(entry.getTargetId()).contains("String");
    assertThat(entry.getClientIp()).isEmpty();
  }

  @Test
  void onDenied_request_namesTheMethodAndPath() {
    UUID userId = UUID.randomUUID();

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onDenied(
          denied(staff(userId.toString()), new MockHttpServletRequest("DELETE", "/api/v1/menu")));
    }

    AuditEntry entry = saved();
    assertThat(entry.getActorId()).contains(userId);
    assertThat(entry.getTargetType()).contains("request");
    assertThat(entry.getTargetId()).contains("DELETE /api/v1/menu");
  }

  private AuditEntry saved() {
    ArgumentCaptor<AuditEntry> entry = ArgumentCaptor.captor();
    verify(entries).save(entry.capture());
    return entry.getValue();
  }

  private static Authentication staff(String name) {
    return UsernamePasswordAuthenticationToken.authenticated(
        name, null, List.of(new SimpleGrantedAuthority("ROLE_STAFF")));
  }

  private static AuthorizationDeniedEvent<Object> denied(Authentication caller, Object source) {
    return new AuthorizationDeniedEvent<>(() -> caller, source, new AuthorizationDecision(false));
  }
}
