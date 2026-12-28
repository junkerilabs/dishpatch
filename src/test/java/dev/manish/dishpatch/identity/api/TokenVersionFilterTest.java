package dev.manish.dishpatch.identity.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.application.TokenVersions;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import jakarta.servlet.FilterChain;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

class TokenVersionFilterTest {

  private final TokenVersions versions = mock(TokenVersions.class);
  private final HandlerExceptionResolver resolver = mock(HandlerExceptionResolver.class);
  private final TokenVersionFilter filter = new TokenVersionFilter(versions, resolver);
  private final FilterChain chain = mock(FilterChain.class);
  private final UUID subject = UUID.randomUUID();

  @AfterEach
  void clearCaller() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void tenantToken_withNoTenantBound_passesUnchecked() throws Exception {
    // Webhooks, health and the operator API bind no tenant; a tenant token grants nothing there
    // and must not be refused just for arriving (KAN-249).
    signIn(tenantToken(3));

    filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);

    verify(chain).doFilter(any(), any());
    verifyNoInteractions(versions);
  }

  @Test
  void tenantToken_withTenantBound_isCheckedAgainstTheAccount() throws Exception {
    signIn(tenantToken(3));
    when(versions.isCurrentForUser(subject, 3)).thenReturn(false);
    when(resolver.resolveException(any(), any(), any(), any())).thenReturn(new ModelAndView());

    try (TenantContext.Scope tenant = TenantContext.open(UUID.randomUUID())) {
      filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);
    }

    verify(versions).isCurrentForUser(subject, 3);
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  void operatorToken_isCheckedEvenWithNoTenantBound() throws Exception {
    signIn(operatorToken(2));
    when(versions.isCurrentForOperator(subject, 2)).thenReturn(false);
    when(resolver.resolveException(any(), any(), any(), any())).thenReturn(new ModelAndView());

    filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);

    verify(versions).isCurrentForOperator(subject, 2);
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  void currentOperatorToken_andVersionlessToken_pass() throws Exception {
    signIn(operatorToken(2));
    when(versions.isCurrentForOperator(subject, 2)).thenReturn(true);
    filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);

    signIn(Jwt.withTokenValue("token").header("alg", "none").subject(subject.toString()).build());
    filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);

    verify(chain, times(2)).doFilter(any(), any());
  }

  @Test
  void operatorAccessToken_isCheckedAgainstItsSession_evenWithNoTenantBound() throws Exception {
    UUID tenantId = UUID.randomUUID();
    UUID sessionId = UUID.randomUUID();
    signIn(operatorAccessToken(tenantId, sessionId));
    when(versions.isCurrentForOperatorAccess(subject, tenantId, sessionId, 2))
        .thenReturn(true, false);
    when(resolver.resolveException(any(), any(), any(), any())).thenReturn(new ModelAndView());

    filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);
    filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);

    verify(chain, times(1)).doFilter(any(), any());
  }

  @Test
  void operatorAccessToken_withoutSession_isRefused() throws Exception {
    signIn(operatorAccessToken(UUID.randomUUID(), null));
    when(resolver.resolveException(any(), any(), any(), any())).thenReturn(new ModelAndView());

    filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);

    verify(chain, never()).doFilter(any(), any());
    verifyNoInteractions(versions);
  }

  private Jwt operatorAccessToken(UUID tenantId, UUID sessionId) {
    Jwt.Builder token =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .subject(subject.toString())
            .audience(List.of(TokenAudience.OPERATOR_ACCESS.claimValue()))
            .claim(AccessTokenIssuer.TENANT_CLAIM, tenantId.toString())
            .claim(AccessTokenIssuer.TOKEN_VERSION_CLAIM, 2L);
    if (sessionId != null) {
      token.claim(AccessTokenIssuer.ACCESS_SESSION_CLAIM, sessionId.toString());
    }
    return token.build();
  }

  private Jwt tenantToken(long version) {
    return Jwt.withTokenValue("token")
        .header("alg", "none")
        .subject(subject.toString())
        .claim(AccessTokenIssuer.TENANT_CLAIM, UUID.randomUUID().toString())
        .claim(AccessTokenIssuer.TOKEN_VERSION_CLAIM, version)
        .build();
  }

  private Jwt operatorToken(long version) {
    return Jwt.withTokenValue("token")
        .header("alg", "none")
        .subject(subject.toString())
        .claim(AccessTokenIssuer.TOKEN_VERSION_CLAIM, version)
        .build();
  }

  private void signIn(Jwt token) {
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(token));
  }
}
