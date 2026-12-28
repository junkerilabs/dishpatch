package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.shared.error.DomainException;
import jakarta.servlet.DispatcherType;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class OperatorAccessAuditTest {

  private static final String ORDER = "/api/v1/orders/%s".formatted(UUID.randomUUID());

  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final OperatorAccessAudit audit = new OperatorAccessAudit(events);
  private final MockHttpServletResponse response = new MockHttpServletResponse();

  @BeforeEach
  void signInInsideRestaurant() {
    signIn(TokenAudience.OPERATOR_ACCESS);
  }

  @AfterEach
  void signOut() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void openingOneOrder_isLoggedBeforeItIsAnswered() {
    audit.preHandle(request("GET", ORDER, null), response, this);

    AuditEvent event = published();
    assertThat(event.action()).isEqualTo("OPERATOR_ACCESS_VIEWED");
    assertThat(event.targetId()).isEqualTo("GET %s".formatted(ORDER));
  }

  @Test
  void export_needsReason_andIsLoggedOnce_beforeTheFileIsWritten() {
    String export = "/api/v1/admin/customers/export";
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> audit.preHandle(request("GET", export, null), response, this));

    MockHttpServletRequest request = request("GET", export, "Moving%20lists");
    audit.preHandle(request, response, this);
    request.setDispatcherType(DispatcherType.ASYNC);
    audit.preHandle(request, response, this);
    audit.afterCompletion(request, response, this, null);

    AuditEvent event = published();
    assertThat(event.action()).isEqualTo("OPERATOR_ACCESS_VIEWED");
    assertThat(event.targetId()).isEqualTo("GET %s".formatted(export));
    assertThat(event.detail()).isEqualTo("Moving lists");
  }

  @Test
  void listing_isNotLogged() {
    MockHttpServletRequest request = request("GET", "/api/v1/orders", null);

    audit.preHandle(request, response, this);
    audit.afterCompletion(request, response, this, null);

    verifyNoInteractions(events);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "%20%20", "100%", "a%00b", "a%0Ab"})
  void refund_withoutReadableReason_isRefused(String reason) {
    MockHttpServletRequest request = request("POST", "%s/refunds".formatted(ORDER), reason);

    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> audit.preHandle(request, response, this))
        .satisfies(refusal ->
            assertThat(refusal.code()).isEqualTo(SecurityErrorCode.OPERATOR_REASON_REQUIRED));
    verifyNoInteractions(events);
  }

  @Test
  void refund_withTooLongReason_isRefused() {
    MockHttpServletRequest request =
        request(
            "POST", "%s/refunds".formatted(ORDER), "a".repeat(OperatorAccessAudit.MAX_REASON + 1));

    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> audit.preHandle(request, response, this));
  }

  @Test
  void refund_isLoggedWithItsReasonAndHowItEnded() {
    MockHttpServletRequest request =
        request("POST", "%s/refunds".formatted(ORDER), "Caf%C3%A9%20froid");
    response.setStatus(422);

    audit.preHandle(request, response, this);
    verifyNoInteractions(events);
    audit.afterCompletion(request, response, this, null);

    AuditEvent event = published();
    assertThat(event.action()).isEqualTo("OPERATOR_ACCESS_CHANGED");
    assertThat(event.outcome()).isEqualTo(AuditEvent.Outcome.FAILURE);
    assertThat(event.detail()).isEqualTo("Café froid");
  }

  @Test
  void theRestaurantsOwnPeople_areLeftAlone() {
    signIn(TokenAudience.STAFF);
    MockHttpServletRequest request = request("POST", "%s/refunds".formatted(ORDER), null);

    assertThat(audit.preHandle(request, response, this)).isTrue();
    audit.afterCompletion(request, response, this, null);

    verifyNoInteractions(events);
  }

  private AuditEvent published() {
    ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
    verify(events).publishEvent(event.capture());
    return event.getValue();
  }

  private static MockHttpServletRequest request(String method, String path, String reason) {
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    if (reason != null) {
      request.addHeader(OperatorAccessAudit.REASON_HEADER, reason);
    }
    return request;
  }

  private static void signIn(TokenAudience audience) {
    Jwt token =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .subject(UUID.randomUUID().toString())
            .audience(List.of(audience.claimValue()))
            .build();
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(token));
  }
}
