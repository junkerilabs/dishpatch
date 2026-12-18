package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@WebMvcTest(
    excludeAutoConfiguration = UserDetailsServiceAutoConfiguration.class,
    // FRONTEND is a compile-time constant, so javac inlines it into the annotation.
    properties =
        "dishpatch.cors.allowed-origins="
            + SecurityConfigurationTest.FRONTEND) // skipcq: JAVA-W1060
@Import({SecurityConfiguration.class, AccessTokenConfiguration.class})
class SecurityConfigurationTest {

  static final String FRONTEND = "https://app.example.com";
  private static final String OTHER_SITE = "https://evil.example.net";

  private static final UUID USER = UUID.fromString("0b1f4c7e-3c2a-4f1e-9d7a-5a8e2c6b1d40");
  private static final UUID TENANT = UUID.fromString("7d2e9a10-6b4c-4c3f-8e21-9f0a1b2c3d4e");

  @Autowired private MockMvc mockMvc;
  @Autowired private AccessTokenIssuer accessTokens;

  @Test
  void get_anonymous_isUnauthorizedWithBearerChallenge() throws Exception {
    mockMvc
        .perform(get("/anything"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string("WWW-Authenticate", containsString("Bearer")));
  }

  @Test
  void get_invalidToken_isUnauthorized() throws Exception {
    mockMvc
        .perform(get("/anything").header("Authorization", "Bearer not-a-token"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string("WWW-Authenticate", containsString("invalid_token")));
  }

  @Test
  void get_validCustomerTokenWithoutRule_isForbidden() throws Exception {
    mockMvc
        .perform(get("/api/v1/menus").header("Authorization", bearer(customerToken())))
        .andExpect(status().isForbidden());
  }

  @Test
  void get_validOperatorTokenOnPlatformRouteWithoutRule_isForbidden() throws Exception {
    mockMvc
        .perform(get("/api/v1/platform/tenants").header("Authorization", bearer(operatorToken())))
        .andExpect(status().isForbidden());
  }

  @Test
  void get_operatorTokenOutsidePlatformRoutes_isUnauthorized() throws Exception {
    mockMvc
        .perform(get("/api/v1/menus").header("Authorization", bearer(operatorToken())))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void get_customerTokenOnPlatformRoute_isUnauthorized() throws Exception {
    mockMvc
        .perform(get("/api/v1/platform/tenants").header("Authorization", bearer(customerToken())))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void post_bearerTokenWithoutCsrfToken_skipsTheCsrfCheck() throws Exception {
    // An invalid token gets 401 from the token check; a CSRF rejection would have been 403.
    mockMvc
        .perform(post("/anything").header("Authorization", "Bearer not-a-token"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void post_cookieRequestWithoutCsrfToken_isForbidden() throws Exception {
    mockMvc
        .perform(post("/anything").cookie(new Cookie("refresh_token", "anything")))
        .andExpect(status().isForbidden());
  }

  @Test
  void get_withToken_createsNoSession() throws Exception {
    MvcResult result =
        mockMvc
            .perform(get("/api/v1/menus").header("Authorization", bearer(customerToken())))
            .andExpect(header().doesNotExist("Set-Cookie"))
            .andReturn();

    assertThat(result.getRequest().getSession(false)).isNull();
  }

  private String customerToken() {
    return accessTokens
        .issueForTenant(TokenAudience.CUSTOMER, USER, TENANT, List.of("customer"))
        .value();
  }

  private String operatorToken() {
    return accessTokens.issueForOperator(USER, List.of("platform_operator")).value();
  }

  private static String bearer(String token) {
    return "Bearer " + token;
  }

  @Test
  void get_authenticatedWithoutRule_isForbidden() throws Exception {
    mockMvc.perform(get("/anything").with(user("someone"))).andExpect(status().isForbidden());
  }

  @Test
  void post_authenticatedWithoutCsrfToken_isForbiddenByDefaultRule() throws Exception {
    mockMvc.perform(post("/anything").with(user("someone"))).andExpect(status().isForbidden());
  }

  @Test
  void get_anyRequest_setsNoSessionCookie() throws Exception {
    mockMvc
        .perform(get("/anything"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().doesNotExist("Set-Cookie"));
  }

  @Test
  void post_withoutCsrfToken_createsNoSession() throws Exception {
    MvcResult result =
        mockMvc.perform(post("/anything")).andExpect(status().isForbidden()).andReturn();

    assertThat(result.getRequest().getSession(false)).isNull();
  }

  @Test
  void get_anyRequest_carriesSecurityHeaders() throws Exception {
    mockMvc
        .perform(get("/anything"))
        .andExpect(header().string("X-Content-Type-Options", "nosniff"))
        .andExpect(header().string("X-Frame-Options", "DENY"))
        .andExpect(header().string("Referrer-Policy", "no-referrer"))
        .andExpect(
            header()
                .string(
                    "Content-Security-Policy", SecurityConfiguration.API_CONTENT_SECURITY_POLICY))
        .andExpect(
            header().string("Cache-Control", "no-cache, no-store, max-age=0, must-revalidate"));
  }

  @Test
  void get_overHttps_setsHsts() throws Exception {
    mockMvc
        .perform(get("/anything").secure(true))
        .andExpect(
            header().string("Strict-Transport-Security", "max-age=31536000 ; includeSubDomains"));
  }

  @Test
  void get_overPlainHttp_omitsHsts() throws Exception {
    mockMvc.perform(get("/anything")).andExpect(header().doesNotExist("Strict-Transport-Security"));
  }

  @Test
  void get_docsUi_getsTheDocsPolicy() throws Exception {
    mockMvc
        .perform(get("/swagger-ui/index.html"))
        .andExpect(
            header()
                .string(
                    "Content-Security-Policy", SecurityConfiguration.DOCS_CONTENT_SECURITY_POLICY));
  }

  @Test
  void preflight_allowedOrigin_isAnsweredAndCached() throws Exception {
    mockMvc
        .perform(
            options("/api/v1/orders")
                .header("Origin", FRONTEND)
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "authorization, content-type"))
        .andExpect(status().isOk())
        .andExpect(header().string("Access-Control-Allow-Origin", FRONTEND))
        .andExpect(header().string("Access-Control-Allow-Credentials", "true"))
        .andExpect(header().string("Access-Control-Max-Age", "3600"))
        .andExpect(header().string("Vary", containsString("Origin")));
  }

  @Test
  void preflight_otherOrigin_isRefused() throws Exception {
    mockMvc
        .perform(
            options("/api/v1/orders")
                .header("Origin", OTHER_SITE)
                .header("Access-Control-Request-Method", "GET"))
        .andExpect(status().isForbidden())
        .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
  }

  @Test
  void preflight_unlistedMethod_isRefused() throws Exception {
    mockMvc
        .perform(
            options("/api/v1/orders")
                .header("Origin", FRONTEND)
                .header("Access-Control-Request-Method", "TRACE"))
        .andExpect(status().isForbidden());
  }

  @Test
  void preflight_unlistedHeader_isRefused() throws Exception {
    mockMvc
        .perform(
            options("/api/v1/orders")
                .header("Origin", FRONTEND)
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "X-Debug"))
        .andExpect(status().isForbidden());
  }

  @Test
  void get_otherOrigin_isRefusedWithoutCorsHeaders() throws Exception {
    mockMvc
        .perform(get("/api/v1/orders").header("Origin", OTHER_SITE))
        .andExpect(status().isForbidden())
        .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
  }

  @Test
  void get_allowedOrigin_exposesOnlyListedHeaders() throws Exception {
    mockMvc
        .perform(get("/api/v1/orders").header("Origin", FRONTEND))
        .andExpect(header().string("Access-Control-Allow-Origin", FRONTEND))
        .andExpect(
            header()
                .string("Access-Control-Expose-Headers", "Location, Retry-After, X-Request-Id"));
  }
}
