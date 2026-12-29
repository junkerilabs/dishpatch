package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.identity.domain.ActorType;
import dev.manish.dishpatch.identity.domain.AuditEntry;
import dev.manish.dishpatch.identity.domain.OperatorAuditEvent;
import dev.manish.dishpatch.identity.domain.PlatformAuditEntry;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.infrastructure.AuditEntryRepository;
import dev.manish.dishpatch.identity.infrastructure.PlatformAuditEntryRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.event.AuthorizationDeniedEvent;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

// The scope variables are only closed, never read, which javac's "try" lint reports.
@SuppressWarnings("try")
class AuditRecorderTest {

  private final AuditEntryRepository entries = mock();
  private final PlatformAuditEntryRepository platformEntries = mock();
  private final AuditRecorder recorder = new AuditRecorder(entries, platformEntries);

  @AfterEach
  void clearCaller() {
    SecurityContextHolder.clearContext();
    RequestContextHolder.resetRequestAttributes();
  }

  @Test
  void onAuditEvent_byAnonymousRequestOutsideTenant_isNotRecorded() {
    RequestContextHolder.setRequestAttributes(
        new ServletRequestAttributes(new MockHttpServletRequest()));

    recorder.onAuditEvent(AuditEvent.onUser("PASSWORD_CHANGED", UUID.randomUUID()));

    verifyNoInteractions(entries, platformEntries);
  }

  @Test
  void onAuditEvent_byJobOutsideTenant_goesToThePlatformLogAsTheSystems() {
    UUID tenantId = UUID.randomUUID();

    recorder.onAuditEvent(
        new AuditEvent("FEE_STARTED", AuditEvent.Outcome.SUCCESS, null, "fee_tier", "f-1")
            .forTenant(tenantId)
            .withDetail("Fee: 1.00 to 0.50"));

    ArgumentCaptor<PlatformAuditEntry> entry = ArgumentCaptor.captor();
    verify(platformEntries).save(entry.capture());
    assertThat(entry.getValue().getActorType()).isEqualTo(ActorType.SYSTEM);
    assertThat(entry.getValue().getActorId()).isEmpty();
    assertThat(entry.getValue().getTenantId()).contains(tenantId);
    assertThat(entry.getValue().getDetail()).contains("Fee: 1.00 to 0.50");
    verifyNoInteractions(entries);
  }

  /** A change a person asked for and a job finished stays that person's. */
  @Test
  void onAuditEvent_byJobForNamedPerson_isMarkedAsTheUsers() {
    UUID userId = UUID.randomUUID();

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onAuditEvent(
          new AuditEvent("EXPORT_SENT", AuditEvent.Outcome.SUCCESS, userId, "export", "e-1"));
    }

    assertThat(saved().getActorType()).isEqualTo(ActorType.USER);
    assertThat(saved().getActorId()).contains(userId);
    verifyNoInteractions(platformEntries);
  }

  @Test
  void onAuditEvent_operatorOnTenant_goesToThatTenantsLogMarkedOperator() {
    UUID operatorId = UUID.randomUUID();
    SecurityContextHolder.getContext().setAuthentication(operator(operatorId));

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onAuditEvent(AuditEvent.onUser("PASSWORD_CHANGED", UUID.randomUUID()));
    }

    assertThat(saved().getActorType()).isEqualTo(ActorType.OPERATOR);
    assertThat(saved().getActorId()).contains(operatorId);
    verifyNoInteractions(platformEntries);
  }

  @Test
  void onAuditEvent_operatorOutsideTenant_goesToThePlatformLog() {
    UUID operatorId = UUID.randomUUID();
    SecurityContextHolder.getContext().setAuthentication(operator(operatorId));

    recorder.onAuditEvent(
        new AuditEvent("PLAN_CHANGED", AuditEvent.Outcome.SUCCESS, null, "plan", "p-1"));

    ArgumentCaptor<PlatformAuditEntry> entry = ArgumentCaptor.captor();
    verify(platformEntries).save(entry.capture());
    assertThat(entry.getValue().getActorId()).contains(operatorId);
    assertThat(entry.getValue().getAction()).isEqualTo("PLAN_CHANGED");
    assertThat(entry.getValue().getOutcome()).isEqualTo(AuditEvent.Outcome.SUCCESS);
    assertThat(entry.getValue().getTargetType()).contains("plan");
    assertThat(entry.getValue().getTargetId()).contains("p-1");
    assertThat(entry.getValue().getRequest().clientIp()).isNull();
    verifyNoInteractions(entries);
  }

  @Test
  void onOperatorAuditEvent_isRecordedInThePlatformLogWithTheOperator() {
    UUID operatorId = UUID.randomUUID();

    recorder.onOperatorAuditEvent(
        new OperatorAuditEvent(
            new AuditEvent(
                "OPERATOR_SIGN_IN_SUCCEEDED",
                AuditEvent.Outcome.SUCCESS,
                operatorId,
                "operator",
                operatorId.toString()),
            operatorId));

    ArgumentCaptor<PlatformAuditEntry> entry = ArgumentCaptor.captor();
    verify(platformEntries).save(entry.capture());
    assertThat(entry.getValue().getActorId()).contains(operatorId);
    verifyNoInteractions(entries);
  }

  /** What an operator does inside a restaurant goes to its own log, for its owner (KAN-349). */
  @Test
  void onOperatorAuditEvent_namingTheBoundTenant_goesToThatTenantsLog() {
    UUID operatorId = UUID.randomUUID();
    UUID tenantId = UUID.randomUUID();
    OperatorAuditEvent event =
        new OperatorAuditEvent(
            new AuditEvent(
                    "OPERATOR_ACCESS_STARTED",
                    AuditEvent.Outcome.SUCCESS,
                    operatorId,
                    "operator_access",
                    "s-1")
                .forTenant(tenantId),
            operatorId);

    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      recorder.onOperatorAuditEvent(event);
    }

    assertThat(saved().getActorType()).isEqualTo(ActorType.OPERATOR);
    assertThat(saved().getActorId()).contains(operatorId);
    verifyNoInteractions(platformEntries);
  }

  /** A paired till or kitchen screen acts under its own id, not as one of the users (KAN-362). */
  @Test
  void onAuditEvent_byDevice_namesTheDevice() {
    UUID deviceId = UUID.randomUUID();
    Jwt token =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .subject(deviceId.toString())
            .audience(List.of(TokenAudience.DEVICE.claimValue()))
            .build();
    SecurityContextHolder.getContext()
        .setAuthentication(new JwtAuthenticationToken(token, List.of()));

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onAuditEvent(
          new AuditEvent("ITEM_SOLD_OUT", AuditEvent.Outcome.SUCCESS, null, "menu_item", "i-1"));
    } finally {
      SecurityContextHolder.clearContext();
    }

    assertThat(saved().getActorType()).isEqualTo(ActorType.DEVICE);
    assertThat(saved().getActorId()).contains(deviceId);
  }

  /** A person who entered their PIN on a till acts as themselves, and the log keeps the till. */
  @Test
  void onAuditEvent_byPersonOnTill_namesBoth() {
    UUID userId = UUID.randomUUID();
    UUID deviceId = UUID.randomUUID();
    signInAs(
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .subject(userId.toString())
            .audience(List.of(TokenAudience.STAFF.claimValue()))
            .claim(AccessTokenIssuer.DEVICE_CLAIM, deviceId.toString())
            .build());

    record("ORDER_STATUS_CHANGED", null);

    assertThat(saved().getActorType()).isEqualTo(ActorType.USER);
    assertThat(saved().getActorId()).contains(userId);
    assertThat(saved().getDeviceId()).contains(deviceId);
  }

  /** The till asks for the sign-in, and the person whose PIN it was signs in. */
  @Test
  void onAuditEvent_forPersonTheTillSignsIn_namesThePerson() {
    UUID userId = UUID.randomUUID();
    UUID deviceId = UUID.randomUUID();
    signInAs(
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .subject(deviceId.toString())
            .audience(List.of(TokenAudience.DEVICE.claimValue()))
            .build());

    record("PIN_SIGN_IN_SUCCEEDED", userId);

    assertThat(saved().getActorType()).isEqualTo(ActorType.USER);
    assertThat(saved().getActorId()).contains(userId);
    assertThat(saved().getDeviceId()).contains(deviceId);
  }

  private void record(String action, UUID actorId) {
    RequestContextHolder.setRequestAttributes(
        new ServletRequestAttributes(new MockHttpServletRequest()));
    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onAuditEvent(
          new AuditEvent(action, AuditEvent.Outcome.SUCCESS, actorId, "device", "d-1"));
    }
  }

  private static void signInAs(Jwt token) {
    SecurityContextHolder.getContext()
        .setAuthentication(new JwtAuthenticationToken(token, List.of()));
  }

  /** Never into another restaurant's log. */
  @Test
  void onOperatorAuditEvent_namingAnotherTenant_goesToThePlatformLog() {
    UUID operatorId = UUID.randomUUID();
    OperatorAuditEvent event =
        new OperatorAuditEvent(
            new AuditEvent(
                    "OPERATOR_ACCESS_STARTED",
                    AuditEvent.Outcome.SUCCESS,
                    operatorId,
                    "operator_access",
                    "s-1")
                .forTenant(UUID.randomUUID()),
            operatorId);

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onOperatorAuditEvent(event);
    }

    verify(platformEntries).save(any());
    verifyNoInteractions(entries);
  }

  @Test
  void onAuditEvent_staffInTenant_isMarkedUser() {
    SecurityContextHolder.getContext().setAuthentication(staff(UUID.randomUUID().toString()));

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onAuditEvent(AuditEvent.onUser("PASSWORD_CHANGED", UUID.randomUUID()));
    }

    assertThat(saved().getActorType()).isEqualTo(ActorType.USER);
  }

  @Test
  void onSignInFailed_notPasswordAttempt_isNotRecorded() {
    Authentication other = new TestingAuthenticationToken("someone", TestData.password());

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onSignInFailed(
          new AuthenticationFailureBadCredentialsEvent(other, new BadCredentialsException("no")));
    }

    verifyNoInteractions(entries);
  }

  @Test
  void onDenied_callerNamedByEmailOnAnUnknownSource_isRecordedWithoutActorOrRequest() {
    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onDenied(denied(staff(TestData.email()), "report"));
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

  @Test
  void onAuditEvent_actorNamedByTheEvent_isRecordedAsTheActor() {
    UUID actorId = UUID.randomUUID();
    SecurityContextHolder.getContext().setAuthentication(staff(UUID.randomUUID().toString()));

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onAuditEvent(
          new AuditEvent("ROLE_GRANTED", AuditEvent.Outcome.SUCCESS, actorId, "user_role", "x"));
    }

    assertThat(saved().getActorId()).contains(actorId);
  }

  @Test
  void onAuditEvent_signedInCaller_isRecordedAsTheActor() {
    UUID callerId = UUID.randomUUID();
    SecurityContextHolder.getContext().setAuthentication(staff(callerId.toString()));

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onAuditEvent(AuditEvent.onUser("PASSWORD_CHANGED", UUID.randomUUID()));
    }

    assertThat(saved().getActorId()).contains(callerId);
  }

  @ParameterizedTest
  @MethodSource("callersWhoAreNotSignedIn")
  void onAuditEvent_callerNotSignedIn_isRecordedWithoutActor(Authentication caller) {
    SecurityContextHolder.getContext().setAuthentication(caller);

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onAuditEvent(AuditEvent.onUser("PASSWORD_CHANGED", UUID.randomUUID()));
    }

    assertThat(saved().getActorId()).isEmpty();
  }

  @ParameterizedTest
  @MethodSource("callersWhoAreNotSignedIn")
  void onDenied_callerNotSignedIn_isNotRecorded(Authentication caller) {
    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onDenied(denied(caller, new MockHttpServletRequest("GET", "/api/v1/staff")));
    }

    verify(entries, never()).save(any());
  }

  @Test
  void onDenied_longPath_isCutToTheColumnSize() {
    String path = "/api/v1/" + "a".repeat(400);

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onDenied(
          denied(staff(UUID.randomUUID().toString()), new MockHttpServletRequest("GET", path)));
    }

    assertThat(saved().getTargetId())
        .hasValueSatisfying(id -> assertThat(id).hasSize(254).startsWith("GET /api/v1/aaa"));
  }

  @Test
  void onSignIn_account_isRecordedAsItsOwnActor() {
    UUID userId = UUID.randomUUID();
    SignInUser user =
        new SignInUser(
            userId,
            UUID.randomUUID(),
            TestData.email(),
            "hash",
            true,
            false,
            true,
            Set.of(Role.CUSTOMER));

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onSignIn(
          new AuthenticationSuccessEvent(
              UsernamePasswordAuthenticationToken.authenticated(user, null, List.of())));
    }

    AuditEntry entry = saved();
    assertThat(entry.getAction()).isEqualTo("SIGN_IN_SUCCEEDED");
    assertThat(entry.getActorId()).contains(userId);
  }

  @Test
  void onSignIn_principalThatIsNotAnAccount_isNotRecorded() {
    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onSignIn(
          new AuthenticationSuccessEvent(
              new TestingAuthenticationToken("someone", TestData.password())));
    }

    verifyNoInteractions(entries);
  }

  @Test
  void onSignInFailed_blankEmail_isRecordedWithPlaceholderTarget() {
    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      recorder.onSignInFailed(
          new AuthenticationFailureBadCredentialsEvent(
              UsernamePasswordAuthenticationToken.unauthenticated("  ", TestData.password()),
              new BadCredentialsException("no")));
    }

    AuditEntry entry = saved();
    assertThat(entry.getAction()).isEqualTo("SIGN_IN_FAILED");
    assertThat(entry.getTargetId()).contains("-");
  }

  static List<Authentication> callersWhoAreNotSignedIn() {
    return Arrays.asList(
        null,
        new AnonymousAuthenticationToken(
            TestData.secret("", 16),
            "anonymousUser",
            AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")),
        UsernamePasswordAuthenticationToken.unauthenticated(
            UUID.randomUUID().toString(), TestData.password()));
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

  private static Authentication operator(UUID id) {
    return UsernamePasswordAuthenticationToken.authenticated(
        id.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));
  }

  private static AuthorizationDeniedEvent<Object> denied(Authentication caller, Object source) {
    return new AuthorizationDeniedEvent<>(() -> caller, source, new AuthorizationDecision(false));
  }
}
