package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.tenancy.TenancyErrorCode;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import jakarta.servlet.FilterChain;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

class TenantMatchFilterTest {

  private static final UUID PASTA = UUID.fromString("7d2e9a10-6b4c-4c3f-8e21-9f0a1b2c3d4e");
  private static final UUID TACOS = UUID.fromString("0b1f4c7e-3c2a-4f1e-9d7a-5a8e2c6b1d40");

  private final HandlerExceptionResolver resolver = mock(HandlerExceptionResolver.class);
  private final FilterChain chain = mock(FilterChain.class);
  private final TenantMatchFilter filter = new TenantMatchFilter(resolver);
  private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/x");
  private final MockHttpServletResponse response = new MockHttpServletResponse();

  @AfterEach
  void clearCaller() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void tokenForTheNamedTenant_passes() throws Exception {
    signIn(token(PASTA.toString()));

    try (TenantContext.Scope scope = TenantContext.open(PASTA)) {
      filter.doFilter(request, response, chain);
    }

    verify(chain).doFilter(request, response);
  }

  @Test
  void tokenForAnotherTenant_isRefusedAsMismatch() throws Exception {
    signIn(token(TACOS.toString()));
    when(resolver.resolveException(any(), any(), isNull(), any())).thenReturn(new ModelAndView());

    try (TenantContext.Scope scope = TenantContext.open(PASTA)) {
      filter.doFilter(request, response, chain);
    }

    verify(chain, never()).doFilter(any(), any());
    verify(resolver)
        .resolveException(
            any(),
            any(),
            isNull(),
            argThat(failure ->
                failure instanceof DomainException refusal
                    && refusal.code() == TenancyErrorCode.TENANT_MISMATCH));
  }

  @Test
  void tokenWithoutTenant_isRefusedOnTenantRequest() throws Exception {
    signIn(token(null));
    when(resolver.resolveException(any(), any(), isNull(), any())).thenReturn(new ModelAndView());

    try (TenantContext.Scope scope = TenantContext.open(PASTA)) {
      filter.doFilter(request, response, chain);
    }

    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  void mismatchWithoutProblemWriter_isThrown() {
    signIn(token(TACOS.toString()));

    try (TenantContext.Scope scope = TenantContext.open(PASTA)) {
      assertThatThrownBy(() -> filter.doFilter(request, response, chain))
          .isInstanceOf(DomainException.class);
    }
  }

  @Test
  void requestWithoutTenant_passes() throws Exception {
    signIn(token(TACOS.toString()));

    filter.doFilter(request, response, chain);

    verify(chain).doFilter(request, response);
  }

  @Test
  void anonymousCaller_passes() throws Exception {
    signIn(
        new AnonymousAuthenticationToken(
            TestData.secret("", 16),
            "anonymous",
            AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));

    try (TenantContext.Scope scope = TenantContext.open(PASTA)) {
      filter.doFilter(request, response, chain);
    }

    verify(chain).doFilter(request, response);
    assertThat(response.getStatus()).isEqualTo(200);
  }

  private static void signIn(Authentication caller) {
    SecurityContextHolder.getContext().setAuthentication(caller);
  }

  private static JwtAuthenticationToken token(String tenant) {
    Jwt.Builder jwt =
        Jwt.withTokenValue(TestData.secret("", 40))
            .header("alg", "HS256")
            .subject("user")
            .issuedAt(Instant.EPOCH)
            .expiresAt(Instant.EPOCH.plusSeconds(60));
    if (tenant != null) {
      jwt.claim(AccessTokenIssuer.TENANT_CLAIM, tenant);
    }
    return new JwtAuthenticationToken(jwt.build());
  }
}
