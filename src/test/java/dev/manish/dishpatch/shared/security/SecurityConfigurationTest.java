package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
@Import(SecurityConfiguration.class)
class SecurityConfigurationTest {

  static final String FRONTEND = "https://app.example.com";
  private static final String OTHER_SITE = "https://evil.example.net";

  @Autowired private MockMvc mockMvc;

  @Test
  void get_anonymous_isForbidden() throws Exception {
    mockMvc.perform(get("/anything")).andExpect(status().isForbidden());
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
        .andExpect(status().isForbidden())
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
