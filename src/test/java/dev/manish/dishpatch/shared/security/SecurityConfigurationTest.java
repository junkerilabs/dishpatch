package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.platform.application.Extras;
import dev.manish.dishpatch.shared.web.GlobalExceptionHandler;
import dev.manish.dishpatch.support.TestData;
import jakarta.annotation.security.DenyAll;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authorization.event.AuthorizationDeniedEvent;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@WebMvcTest(
    // Only the test's own handler, so feature controllers and their services stay out of the slice.
    controllers = SecurityConfigurationTest.GuardedController.class,
    excludeAutoConfiguration = UserDetailsServiceAutoConfiguration.class,
    // FRONTEND is a compile-time constant, so javac inlines it into the annotation.
    properties =
        "dishpatch.cors.allowed-origins="
            + SecurityConfigurationTest.FRONTEND) // skipcq: JAVA-W1060
@Import({
  SecurityConfiguration.class,
  EndpointProtection.class,
  AccessTokenConfiguration.class,
  AuthorizationConfiguration.class,
  GlobalExceptionHandler.class,
  SecurityConfigurationTest.GuardedController.class
})
@RecordApplicationEvents
class SecurityConfigurationTest {

  static final String FRONTEND = "https://app.example.com";
  private static final String OTHER_SITE = "https://evil.example.net";

  private static final UUID USER = UUID.fromString("0b1f4c7e-3c2a-4f1e-9d7a-5a8e2c6b1d40");
  private static final UUID TENANT = UUID.fromString("7d2e9a10-6b4c-4c3f-8e21-9f0a1b2c3d4e");

  @Autowired private MockMvc mockMvc;
  @Autowired private AccessTokenIssuer accessTokens;
  @Autowired private ApplicationEvents events;

  // A signed-in order without the website's cookie counts as the app's (KAN-427).
  @MockitoBean private Extras extras;

  /** One handler per kind of rule, to check that each is enforced. */
  @RestController
  static class GuardedController {

    // A path on SecurityConfiguration.PUBLIC_API_PATHS, so anonymous callers reach the handler.
    @PermitAll
    @GetMapping("/api/v1/auth/login")
    String open() {
      return "ok";
    }

    // Not on the public list, so @PermitAll alone does not let anonymous callers in.
    @PermitAll
    @GetMapping("/api/v1/guarded/unlisted")
    String unlisted() {
      return "ok";
    }

    // No rule at all; the build's handler check would refuse this outside a test.
    @GetMapping("/api/v1/guarded/unannotated")
    String unannotated() {
      return "ok";
    }

    @PreAuthorize("hasRole('STAFF')")
    @GetMapping("/api/v1/guarded/staff")
    String staff() {
      return "ok";
    }

    @RolesAllowed("MANAGER")
    @GetMapping("/api/v1/guarded/manager")
    String manager() {
      return "ok";
    }

    @PreAuthorize("hasRole('CUSTOMER')")
    @GetMapping("/api/v1/guarded/customer")
    String customer() {
      return "ok";
    }

    @DenyAll
    @GetMapping("/api/v1/guarded/closed")
    String closed() {
      return "ok";
    }

    // A customer path: the role and a verified email are checked before the handler (KAN-241).
    @PreAuthorize("hasRole('CUSTOMER')")
    @GetMapping("/api/v1/me/addresses")
    String addresses() {
      return "ok";
    }

    // Placing an order: guests, or signed-in callers with a verified email (KAN-241).
    @PreAuthorize("isAnonymous() or hasRole('CUSTOMER')")
    @PostMapping("/api/v1/locations/{locationId}/orders")
    String order() {
      return "ok";
    }

    @PreAuthorize("hasRole('OPERATOR')")
    @GetMapping("/api/v1/platform/guarded")
    String platform() {
      return "ok";
    }
  }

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
  void get_validTokenOnApiPathWithoutHandler_isNotFound() throws Exception {
    mockMvc
        .perform(get("/api/v1/menus").header("Authorization", bearer(customerToken())))
        .andExpect(status().isNotFound());
  }

  @Test
  void get_validTokenOutsideApi_isForbidden() throws Exception {
    mockMvc
        .perform(get("/anything").header("Authorization", bearer(customerToken())))
        .andExpect(status().isForbidden());
  }

  @Test
  void get_permitAllHandlerOnPublicPath_answersAnonymousCallers() throws Exception {
    mockMvc.perform(get("/api/v1/auth/login")).andExpect(status().isOk());
  }

  @Test
  void get_permitAllHandlerOffPublicList_isUnauthorizedForAnonymousCallers() throws Exception {
    mockMvc
        .perform(get("/api/v1/guarded/unlisted"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
  }

  @Test
  void get_permitAllHandlerOffPublicList_answersSignedInCallers() throws Exception {
    mockMvc
        .perform(get("/api/v1/guarded/unlisted").header("Authorization", bearer(customerToken())))
        .andExpect(status().isOk());
  }

  @Test
  void get_handlerWithoutRule_isUnauthorizedForAnonymousCallers() throws Exception {
    mockMvc.perform(get("/api/v1/guarded/unannotated")).andExpect(status().isUnauthorized());
  }

  @Test
  void get_apiPathWithoutHandler_isUnauthorizedForAnonymousCallers() throws Exception {
    mockMvc.perform(get("/api/v1/menus")).andExpect(status().isUnauthorized());
  }

  @Test
  void get_roleHandlerAnonymous_isUnauthorizedProblem() throws Exception {
    mockMvc
        .perform(get("/api/v1/guarded/staff"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string("WWW-Authenticate", containsString("Bearer")))
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(401))
        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
        .andExpect(jsonPath("$.type").value("/problems/unauthenticated"))
        .andExpect(jsonPath("$.instance").value("/api/v1/guarded/staff"));
  }

  @Test
  void get_roleHandlerWrongRole_isForbiddenProblemAndPublishesDenial() throws Exception {
    mockMvc
        .perform(get("/api/v1/guarded/staff").header("Authorization", bearer(customerToken())))
        .andExpect(status().isForbidden())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(403))
        .andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
        .andExpect(jsonPath("$.instance").value("/api/v1/guarded/staff"));

    assertThat(events.stream(AuthorizationDeniedEvent.class)).isNotEmpty();
  }

  @Test
  void get_roleHandlerRightRole_isAllowed() throws Exception {
    mockMvc
        .perform(get("/api/v1/guarded/staff").header("Authorization", bearer(staffToken("STAFF"))))
        .andExpect(status().isOk());
  }

  @Test
  void get_roleHandlerHigherRole_isAllowedThroughTheHierarchy() throws Exception {
    mockMvc
        .perform(get("/api/v1/guarded/staff").header("Authorization", bearer(staffToken("OWNER"))))
        .andExpect(status().isOk());
  }

  @Test
  void get_rolesAllowedHandlerLowerRole_isForbidden() throws Exception {
    mockMvc
        .perform(
            get("/api/v1/guarded/manager").header("Authorization", bearer(staffToken("STAFF"))))
        .andExpect(status().isForbidden());
  }

  @Test
  void get_rolesAllowedHandlerHigherRole_isAllowedThroughTheHierarchy() throws Exception {
    mockMvc
        .perform(
            get("/api/v1/guarded/manager").header("Authorization", bearer(staffToken("OWNER"))))
        .andExpect(status().isOk());
  }

  @Test
  void get_denyAllHandler_refusesEvenTheOwner() throws Exception {
    mockMvc
        .perform(get("/api/v1/guarded/closed").header("Authorization", bearer(staffToken("OWNER"))))
        .andExpect(status().isForbidden());
  }

  @Test
  void get_customerRole_doesNotReachStaffThroughTheHierarchy() throws Exception {
    mockMvc
        .perform(
            get("/api/v1/guarded/customer").header("Authorization", bearer(staffToken("OWNER"))))
        .andExpect(status().isForbidden());
  }

  @Test
  void get_operatorHandlerWithOperatorToken_isAllowed() throws Exception {
    mockMvc
        .perform(get("/api/v1/platform/guarded").header("Authorization", bearer(operatorToken())))
        .andExpect(status().isOk());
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
        .perform(post("/anything").cookie(new Cookie("refresh_token", TestData.secret("", 43))))
        .andExpect(status().isForbidden());
  }

  @Test
  void get_withToken_createsNoSession() throws Exception {
    MvcResult result =
        mockMvc
            .perform(get("/api/v1/menus").header("Authorization", bearer(customerToken())))
            .andExpect(cookie().doesNotExist("JSESSIONID"))
            .andReturn();

    assertThat(result.getRequest().getSession(false)).isNull();
  }

  @Test
  void customerPath_unverifiedCustomer_isForbiddenWithEmailNotVerified() throws Exception {
    mockMvc
        .perform(
            get("/api/v1/me/addresses").header("Authorization", bearer(unverifiedCustomerToken())))
        .andExpect(status().isForbidden())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));
  }

  @Test
  void customerPath_verifiedCustomerIsAllowed_andStaffLackTheRole() throws Exception {
    mockMvc
        .perform(get("/api/v1/me/addresses").header("Authorization", bearer(customerToken())))
        .andExpect(status().isOk());
    mockMvc
        .perform(get("/api/v1/me/addresses").header("Authorization", bearer(staffToken("OWNER"))))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
  }

  @Test
  void placeOrder_guestOrVerifiedCustomer_isAllowed_unverifiedCustomerIsNot() throws Exception {
    String path = "/api/v1/locations/%s/orders".formatted(UUID.randomUUID());
    // csrf() would swap the chain's token repository for every later test, so the guest sends the
    // token from the cookie the way the browser app does.
    Cookie xsrf =
        mockMvc.perform(get("/anything")).andReturn().getResponse().getCookie("__Host-XSRF-TOKEN");
    mockMvc
        .perform(post(path).cookie(xsrf).header("X-XSRF-TOKEN", xsrf.getValue()))
        .andExpect(status().isOk());
    mockMvc
        .perform(post(path).header("Authorization", bearer(customerToken())))
        .andExpect(status().isOk());
    mockMvc
        .perform(post(path).header("Authorization", bearer(unverifiedCustomerToken())))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/api/v1/auth/register",
        "/api/v1/auth/password/forgot",
        "/api/v1/auth/password/reset",
        "/api/v1/auth/email/confirm",
        "/api/v1/auth/email/verify",
        "/api/v1/locations/1/delivery-check",
        "/api/v1/locations/1/cart-check",
        "/api/v1/locations/1/order-quotes",
        "/api/v1/locations/1/orders",
        "/api/v1/orders/lookup/token/payment",
        "/api/v1/orders/lookup/token/payment/confirmation"
      })
  void visitorsInAnApp_needNoCsrfToken_whileBrowsersAndCookiesDo(String path) throws Exception {
    assertThat(mockMvc.perform(post(path)).andReturn().getResponse().getStatus())
        .as("an app")
        .isNotEqualTo(403);

    mockMvc
        .perform(post(path).header("Origin", "https://elsewhere.example.com"))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(post(path).header("Sec-Fetch-Site", "cross-site"))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(post(path).header("Cookie", "__Host-XSRF-TOKEN=token"))
        .andExpect(status().isForbidden());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/api/v1/auth/login",
        "/api/v1/auth/refresh",
        "/api/v1/auth/logout",
        "/api/v1/locations/1/reservations"
      })
  void everythingElse_needsCsrfToken_alsoWithoutCookies(String path) throws Exception {
    mockMvc.perform(post(path)).andExpect(status().isForbidden());
  }

  private String customerToken() {
    return accessTokens
        .issueForTenant(TokenAudience.CUSTOMER, USER, TENANT, List.of("CUSTOMER"), true)
        .value();
  }

  private String unverifiedCustomerToken() {
    return accessTokens
        .issueForTenant(TokenAudience.CUSTOMER, USER, TENANT, List.of("CUSTOMER"), false)
        .value();
  }

  private String staffToken(String role) {
    return accessTokens
        .issueForTenant(TokenAudience.STAFF, USER, TENANT, List.of(role), true)
        .value();
  }

  private String operatorToken() {
    return accessTokens.issueForOperator(USER, List.of("OPERATOR", "OPERATOR_ADMIN")).value();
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
        .andExpect(cookie().doesNotExist("JSESSIONID"));
  }

  @Test
  void get_anyRequest_setsReadableCsrfCookie() throws Exception {
    // Spring Security's single-page-app CSRF setup writes the token where page scripts can read it.
    mockMvc
        .perform(get("/anything"))
        .andExpect(cookie().exists("__Host-XSRF-TOKEN"))
        .andExpect(cookie().httpOnly("__Host-XSRF-TOKEN", false));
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
        .andExpect(header().string("Cross-Origin-Resource-Policy", "same-origin"))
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
                .header("Access-Control-Request-Headers", "authorization, content-type, x-tenant"))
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
