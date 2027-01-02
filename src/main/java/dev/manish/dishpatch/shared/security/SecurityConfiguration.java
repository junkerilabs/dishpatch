package dev.manish.dishpatch.shared.security;

import dev.manish.dishpatch.shared.ratelimit.DatabaseBuckets;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.authorization.AllRequiredFactorsAuthorizationManager;
import org.springframework.security.authorization.AuthenticatedAuthorizationManager;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.CsrfConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.FactorGrantedAuthority;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.header.writers.DelegatingRequestMatcherHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Baseline web security: stateless and deny by default.
 *
 * <p>No endpoint is reachable until a later story grants access to it explicitly. The exceptions
 * are the health and info endpoints, which load balancers and the container runtime call without
 * credentials and which reveal only a status, and the OpenAPI document and its browser UI, which
 * exist only when API documentation is switched on (local development); otherwise those paths have
 * no handler. On the API, only the sign-up, sign-in, refresh and logout paths ({@link
 * #PUBLIC_API_PATHS}) admit anonymous callers; every other API path needs a valid access token, and
 * then its handler's own rule decides. Sessions, form login and HTTP basic are off because the API
 * is stateless and authenticates requests with a bearer access token ({@link
 * AccessTokenConfiguration}). A request without a valid token gets 401.
 *
 * <p>CSRF protection stays on, in Spring Security's single-page-app setup: the token sits in a
 * readable {@code __Host-XSRF-TOKEN} cookie ({@link CsrfCookies}) and comes back in the {@code
 * X-XSRF-TOKEN} header. Spring's resource-server support skips the check for requests that carry a
 * bearer token, because a browser never adds one by itself. Every other unsafe request needs the
 * token, sign-up and sign-in included, so another site cannot sign a browser in to an account it
 * chose. The cookie is Secure and SameSite=Strict, like the refresh cookie it travels with.
 *
 * <p>Every response carries the security headers: HSTS on HTTPS requests, no content sniffing, no
 * framing, no referrer, a same-origin Cross-Origin-Resource-Policy, so another site cannot embed a
 * response, and a Content-Security-Policy that lets a JSON response load nothing. The browser UI
 * for the API documentation gets a policy that allows only its own files. Cross-origin browser
 * calls are allowed only from the exact origins in {@link CorsProperties}.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({
  CorsProperties.class,
  CsrfProperties.class,
  RateLimitProperties.class,
  PlatformAccessProperties.class
})
public class SecurityConfiguration {

  /** Content-Security-Policy for API responses, which are data and never a page. */
  static final String API_CONTENT_SECURITY_POLICY =
      "default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'";

  /**
   * Content-Security-Policy for the documentation UI: its own scripts, styles and images only. Its
   * components set inline style attributes, so inline styles are allowed; inline scripts are not.
   */
  static final String DOCS_CONTENT_SECURITY_POLICY =
      "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline';"
          + " img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'";

  /** How long browsers keep using HTTPS only after seeing the HSTS header. */
  static final Duration HSTS_MAX_AGE = Duration.ofDays(365);

  /** Methods the API uses; anything else is refused in a preflight. */
  static final List<String> CORS_METHODS = List.of("GET", "POST", "PUT", "PATCH", "DELETE");

  /** Request headers a browser may send cross-origin. */
  static final List<String> CORS_REQUEST_HEADERS =
      List.of(
          "Authorization",
          "Content-Type",
          "Idempotency-Key",
          // Where a live order stream left off (KAN-107).
          "Last-Event-ID",
          OperatorAccessAudit.REASON_HEADER,
          "X-Request-Id",
          "X-Tenant",
          RequiresTurnstile.HEADER,
          "X-XSRF-TOKEN");

  /** Response headers a browser script may read cross-origin. */
  static final List<String> CORS_EXPOSED_HEADERS =
      List.of("Location", "Retry-After", "X-Request-Id");

  /**
   * The health paths. Health components such as {@code /actuator/health/db} stay denied, so a
   * caller cannot probe the parts of the system one by one.
   */
  private static final String[] HEALTH_PATHS = {
    "/livez",
    "/readyz",
    "/actuator/health",
    "/actuator/health/liveness",
    "/actuator/health/readiness"
  };

  /**
   * Operator sign-in, open to anonymous callers from an allowed network. The rest of the platform
   * routes need an operator token, also only from an allowed network.
   */
  private static final String[] PLATFORM_AUTH_PATHS = {
    "/api/v1/platform/auth/csrf",
    "/api/v1/platform/auth/login",
    "/api/v1/platform/auth/refresh",
    "/api/v1/platform/auth/logout",
    // A new operator choosing a password with their emailed link (KAN-321), rate limited.
    "/api/v1/platform/auth/invitation",
    // An operator opening a restaurant's admin with a code from the console (KAN-354).
    "/api/v1/auth/operator-access"
  };

  /**
   * The operators' second sign-in step (KAN-199): open to an operator whose password was right,
   * with the token that proves only that. Every other platform route also needs the authenticator
   * code.
   */
  private static final String PLATFORM_SECOND_STEP_PATHS = "/api/v1/platform/auth/totp/**";

  /**
   * How recently an operator must have entered an authenticator code for a sensitive platform
   * action (KAN-242). After that they enter a fresh one at the step-up endpoint.
   */
  static final Duration STEP_UP_WINDOW = Duration.ofMinutes(5);

  private static final String PLATFORM_TENANT = "/api/v1/platform/tenants/*";
  private static final String PLATFORM_MEMBER = PLATFORM_TENANT + "/members/*";
  private static final String PLATFORM_OPERATORS = "/api/v1/platform/operators";
  private static final String PLATFORM_OPERATOR = PLATFORM_OPERATORS + "/*";

  /**
   * Platform actions that need an administrator who entered a code within {@link #STEP_UP_WINDOW}:
   * inviting an owner, changing a member's role, suspending or archiving a tenant, adding or
   * removing a custom domain, deleting a location, resetting an operator's authenticator (KAN-242),
   * resetting a colleague's password, disabling, enabling, unlocking them or ending their sessions
   * (KAN-248), adding an operator or resending their invitation (KAN-321), resetting a staff
   * member's authenticator (KAN-182), exporting the activity log (KAN-163), saving a custom script
   * (KAN-346) or an HTML block on a restaurant's website, and changing or removing a location's
   * provider credentials.
   */
  private static final RequestMatcher PLATFORM_STEP_UP_REQUESTS =
      anyOf(
          HttpMethod.POST,
          PLATFORM_TENANT + "/members/invitations",
          PLATFORM_MEMBER + "/invitation",
          PLATFORM_TENANT + "/suspend",
          PLATFORM_TENANT + "/archive",
          PLATFORM_TENANT + "/domains",
          PLATFORM_OPERATORS,
          PLATFORM_OPERATOR + "/invitation",
          PLATFORM_OPERATOR + "/password-reset",
          PLATFORM_OPERATOR + "/sign-in-reset",
          PLATFORM_OPERATOR + "/disable",
          PLATFORM_OPERATOR + "/enable",
          PLATFORM_OPERATOR + "/revoke-sessions",
          PLATFORM_OPERATOR + "/unlock",
          PLATFORM_TENANT + "/site-design/scripts",
          PLATFORM_TENANT + "/site-design/html-blocks",
          HttpMethod.PUT,
          PLATFORM_MEMBER + "/role",
          PLATFORM_TENANT + "/site-design/scripts/*",
          PLATFORM_TENANT + "/site-design/html-blocks/*",
          PLATFORM_TENANT + "/locations/*/integrations/*",
          HttpMethod.DELETE,
          PLATFORM_TENANT + "/locations/*/integrations/*",
          PLATFORM_OPERATOR + "/totp",
          PLATFORM_MEMBER + "/authenticator",
          PLATFORM_TENANT + "/locations/*",
          PLATFORM_TENANT + "/domains/*",
          HttpMethod.GET,
          "/api/v1/platform/audit-events/export");

  /**
   * Other changes to tenants, their members, locations, device limits, integrations and categories,
   * for administrators only (KAN-242).
   */
  private static final RequestMatcher PLATFORM_ADMIN_REQUESTS =
      anyOf(
          HttpMethod.POST,
          "/api/v1/platform/tenants",
          PLATFORM_TENANT + "/reactivate",
          PLATFORM_TENANT + "/locations",
          PLATFORM_TENANT + "/locations/*/restore",
          PLATFORM_TENANT + "/locations/*/integrations/*/test",
          PLATFORM_TENANT + "/site-design/scripts/*/disable",
          "/api/v1/platform/location-categories",
          "/api/v1/platform/location-categories/*/archive",
          HttpMethod.PUT,
          PLATFORM_TENANT,
          PLATFORM_TENANT + "/branding",
          PLATFORM_TENANT + "/site-design/look",
          PLATFORM_TENANT + "/site-design/sections",
          PLATFORM_TENANT + "/locations/*",
          PLATFORM_TENANT + "/locations/*/categories",
          PLATFORM_TENANT + "/locations/*/device-limit",
          "/api/v1/platform/location-categories/*",
          HttpMethod.DELETE,
          PLATFORM_TENANT + "/site-design/scripts/*",
          PLATFORM_TENANT + "/site-design/html-blocks/*",
          PLATFORM_MEMBER + "/invitation");

  /**
   * Changes to plans, extras, fees and processing rates, for billing operators and above (KAN-242).
   */
  private static final RequestMatcher PLATFORM_BILLING_REQUESTS =
      anyOf(
          HttpMethod.POST,
          "/api/v1/platform/plans",
          "/api/v1/platform/fees/**",
          PLATFORM_TENANT + "/locations/*/processing-rates/**",
          HttpMethod.PUT,
          "/api/v1/platform/plans/*",
          "/api/v1/platform/fees/**",
          PLATFORM_TENANT + "/locations/*/billing",
          PLATFORM_TENANT + "/locations/*/processing-rates/**",
          PLATFORM_TENANT + "/locations/*/fee-tiers",
          PLATFORM_TENANT + "/locations/*/fees",
          "/api/v1/platform/extras/*",
          PLATFORM_TENANT + "/extras/*",
          PLATFORM_TENANT + "/locations/*/extras/*");

  /** The public keys that verify access tokens (KAN-183); other services read them. */
  private static final String SIGNING_KEY_PATHS = "/.well-known/jwks/*";

  /** The API, whose handlers each carry their own authorization rule. */
  private static final String API_PATHS = "/api/**";

  /** Where a paired device exchanges its credential for an access token (KAN-362). */
  private static final String DEVICE_SIGN_IN_PATH = "/api/v1/auth/device";

  /** Where a new device is paired with a code from the admin (KAN-386). */
  private static final String DEVICE_PAIRING_PATH = "/api/v1/auth/device/pairing";

  /** An app finding the restaurant a person means, or whose code they typed, rate limited. */
  private static final String RESTAURANT_LOOKUP_PATH = "/api/v1/restaurant-lookup";

  /** Signing in and staying signed in from an app, with no cookie (KAN-364). */
  private static final String[] APP_SIGN_IN_PATHS = {
    "/api/v1/auth/app/login",
    "/api/v1/auth/app/passkey",
    "/api/v1/auth/app/passkey/options",
    "/api/v1/auth/app/refresh",
    "/api/v1/auth/app/logout"
  };

  /**
   * What a visitor does without signing in, on the website or in an app (KAN-413). An app has no
   * cookies, so on these it needs no CSRF token. A browser always does.
   */
  private static final RequestMatcher APP_VISITOR_REQUESTS =
      new AndRequestMatcher(
          AppRequests::fromApp,
          anyOf(
              HttpMethod.POST,
              "/api/v1/auth/register",
              "/api/v1/auth/password/forgot",
              // The links in the restaurant's emails open in its app (KAN-431).
              "/api/v1/auth/password/reset",
              "/api/v1/auth/email/confirm",
              "/api/v1/auth/email/verify",
              "/api/v1/locations/*/delivery-check",
              "/api/v1/locations/*/cart-check",
              "/api/v1/locations/*/order-quotes",
              "/api/v1/locations/*/orders",
              "/api/v1/orders/lookup/*/payment",
              "/api/v1/orders/lookup/*/payment/confirmation",
              "/api/v1/orders/lookup/*/phones",
              HttpMethod.DELETE,
              "/api/v1/phones/*"));

  /**
   * Where a mail program posts when somebody presses its own "Unsubscribe" (RFC 8058, KAN-514). It
   * has no cookies; the link's token says whose offers stop.
   */
  private static final String STOP_OFFERS_PATH = "/api/v1/offer-emails/links/*/stop";

  /**
   * The only API paths an anonymous caller reaches: the CSRF cookie, signing up and in, the
   * storefront's delivery and cart checks, placing an order, booking a table, a guest's order
   * lookup, and the refresh and logout endpoints, which a browser calls with the refresh cookie
   * instead of an access token. Every other API path needs a valid access token before its
   * handler's own rule is even checked.
   */
  private static final String[] PUBLIC_API_PATHS = {
    "/api/v1/auth/csrf",
    "/api/v1/auth/register",
    "/api/v1/auth/login",
    "/api/v1/auth/passkey",
    "/api/v1/auth/passkey/options",
    "/api/v1/auth/refresh",
    "/api/v1/auth/logout",
    "/api/v1/auth/password/forgot",
    "/api/v1/auth/password/reset",
    "/api/v1/auth/email/confirm",
    "/api/v1/auth/email/verify",
    // A paired device signing in with its own credential (KAN-362), rate limited.
    DEVICE_SIGN_IN_PATH,
    // A new device with a code a manager made (KAN-386), rate limited.
    DEVICE_PAIRING_PATH,
    // The storefront's delivery check, open to visitors and rate limited.
    "/api/v1/locations/*/delivery-check",
    // The storefront's cart check before checkout (KAN-95), open to visitors and rate limited.
    "/api/v1/locations/*/cart-check",
    // An order's full price before it is placed (KAN-309); the handler lets in only guests and
    // signed-in customers. Rate limited.
    "/api/v1/locations/*/order-quotes",
    // Placing an order (KAN-193): guests order without an account; the handler lets in only
    // guests and signed-in customers, and every request is rate limited and idempotent.
    "/api/v1/locations/*/orders",
    // A guest's order lookup (KAN-208), behind Turnstile and rate limited.
    "/api/v1/orders/lookup",
    "/api/v1/orders/lookup/*",
    // The guest's live order stream by the same link (KAN-107), rate limited.
    "/api/v1/orders/lookup/*/events",
    // A guest starting and confirming the card payment for their order by its link (KAN-229),
    // rate limited.
    "/api/v1/orders/lookup/*/payment",
    "/api/v1/orders/lookup/*/payment/confirmation",
    // A guest's phone that follows their order by its link (KAN-414), rate limited.
    "/api/v1/orders/lookup/*/phones",
    // An app stops messages to its phone by the phone's random id, also after signing out.
    "/api/v1/phones/*",
    // Booking a table (KAN-303) by a guest or a signed-in customer, behind Turnstile, and opening
    // or cancelling the booking by its private link. All rate limited.
    "/api/v1/locations/*/reservations",
    "/api/v1/reservations/links/*",
    "/api/v1/reservations/links/*/cancellation",
    "/api/v1/locations/*/catering-inquiries",
    "/api/v1/locations/*/contact-messages",
    // Buying a gift card (KAN-500) and seeing what is left on one, behind Turnstile, and whether it
    // is paid, by the purchase's own id. All rate limited.
    "/api/v1/locations/*/gift-card-purchases",
    "/api/v1/gift-card-purchases/*",
    "/api/v1/gift-cards/balance",
    // Stopping a restaurant's offers by the link in one of them (KAN-514), and undoing that.
    STOP_OFFERS_PATH,
    "/api/v1/offer-emails/links/*/restart"
  };

  /**
   * Storefront reads anyone may make without signing in: published restaurant data such as
   * locations, their reviews and menus, and the loyalty program. Only {@code GET}; changes to the
   * same resources need an access token, and handlers still state who may see what, for example
   * hidden reviews.
   */
  static final String[] PUBLIC_API_READS = {
    "/api/v1/client-config",
    "/api/v1/site-design",
    "/api/v1/site-design/scripts",
    "/api/v1/site-design/order-scripts",
    // A design that is not live yet, opened by its private link (KAN-311).
    "/api/v1/site-design/previews/*",
    "/api/v1/locations",
    "/api/v1/locations/*",
    "/api/v1/locations/*/order-times",
    "/api/v1/locations/*/gift-card-offer",
    "/api/v1/locations/*/catering",
    "/api/v1/locations/*/catering-menu",
    "/api/v1/locations/*/announcements",
    "/api/v1/locations/*/reviews",
    "/api/v1/locations/*/menu",
    "/api/v1/locations/*/menu/items",
    "/api/v1/locations/*/reservation-options",
    "/api/v1/locations/*/reservation-times",
    "/api/v1/loyalty/program",
    "/api/v1/offer-emails/birthday-treat",
    "/api/v1/location-categories"
  };

  /** Staff administration of the restaurant; managers and owners (owners hold every role below). */
  private static final String ADMIN_PATHS = "/api/v1/admin/**";

  /**
   * A signed-in customer's own data, such as saved addresses, cards, loyalty and their account's
   * export and deletion; staff accounts have none. Only a customer who verified their email gets in
   * (KAN-241).
   */
  private static final String[] CUSTOMER_PATHS = {
    "/api/v1/me/addresses",
    "/api/v1/me/addresses/**",
    "/api/v1/me/export",
    "/api/v1/me/deletion",
    "/api/v1/loyalty/me",
    "/api/v1/loyalty/me/**",
    "/api/v1/locations/*/saved-cards",
    "/api/v1/locations/*/saved-cards/**"
  };

  /**
   * Placing an order or booking a table: open to guests, while a signed-in caller needs a verified
   * email (KAN-241).
   */
  private static final String[] GUEST_CHECKOUT_PATHS = {
    "/api/v1/locations/*/orders", "/api/v1/locations/*/reservations"
  };

  /**
   * Administration that only an owner may start: a new location, publishing the website and testing
   * the mail account.
   */
  private static final String[] OWNER_ONLY_CREATES = {
    "/api/v1/admin/locations",
    "/api/v1/admin/site-design/publish",
    "/api/v1/admin/mail-account/test-emails"
  };

  /**
   * Administration that removes what only an owner may: a location, its own printer broker, or the
   * restaurant's mail account.
   */
  private static final String[] OWNER_ONLY_DELETES = {
    "/api/v1/admin/locations/*",
    "/api/v1/admin/locations/*/printer-broker",
    "/api/v1/admin/mail-account"
  };

  /**
   * Administration that changes what only an owner may: the business's branding, website, accounts
   * with providers, printer brokers, mail account and the staff's sign-in rules.
   */
  private static final String[] OWNER_ONLY_UPDATES = {
    "/api/v1/admin/branding",
    "/api/v1/admin/site-design/draft",
    "/api/v1/admin/locations/*/integrations/*",
    "/api/v1/admin/locations/*/printer-broker",
    "/api/v1/admin/mail-account",
    "/api/v1/admin/sign-in-settings",
    "/api/v1/admin/program-access-settings"
  };

  /**
   * Providers' webhooks (ADR 0012), with no access token and no CSRF token. Stripe proves each call
   * with a signature over the body, which {@code StripeWebhooks} checks (KAN-114); DoorDash with
   * the value the location agreed with it, which {@code DoorDashWebhooks} checks (KAN-151).
   */
  private static final String[] WEBHOOK_PATHS = {"/webhooks/stripe/**", "/webhooks/doordash/*"};

  private static final String[] API_DOCS_PATHS = {
    "/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**"
  };

  /**
   * Builds the filter chain that rejects every request it does not explicitly allow.
   *
   * @param http the security builder supplied by Spring Security
   * @param cors the cross-origin rules
   * @param accessTokens picks the access-token verifier for a request
   * @param jsonMapper the application's JSON mapper, for the 401, 403 and 429 problem documents
   * @param rateLimits the request rate limits
   * @param platformAccess the networks operator routes answer from
   * @param csrfCookies the names of the CSRF cookie
   * @return the configured filter chain
   * @throws Exception if Spring Security cannot build the chain
   */
  @Bean
  @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
  SecurityFilterChain securityFilterChain(
      HttpSecurity http,
      CorsConfigurationSource cors,
      AuthenticationManagerResolver<HttpServletRequest> accessTokens,
      JsonMapper jsonMapper,
      RateLimitProperties rateLimits,
      ObjectProvider<DatabaseBuckets> databaseBuckets,
      PlatformAccessProperties platformAccess,
      CsrfProperties csrfCookies,
      EndpointProtection protection)
      throws Exception {
    AuthorizationManager<RequestAuthorizationContext> platformNetwork =
        fromNetworks(platformAccess.matchers());
    RequestMatcher docs = docsRequests();
    SecurityProblems problems = new SecurityProblems(jsonMapper);
    AuthenticationEntryPoint unauthenticated = problems.authenticationEntryPoint();
    AccessDeniedHandler forbidden = problems.accessDeniedHandler();
    return http.cors(configurer -> configurer.configurationSource(cors))
        .headers(headers ->
            EndpointProtection.headers(headers)
                .addHeaderWriter(contentSecurityPolicy(docs, DOCS_CONTENT_SECURITY_POLICY))
                .addHeaderWriter(
                    contentSecurityPolicy(
                        new NegatedRequestMatcher(docs), API_CONTENT_SECURITY_POLICY)))
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .csrf(csrf -> csrfExceptWebhooks(csrf, csrfCookies))
        .formLogin(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .exceptionHandling(exceptions ->
            exceptions.authenticationEntryPoint(unauthenticated).accessDeniedHandler(forbidden))
        .oauth2ResourceServer(resourceServer ->
            resourceServer
                .authenticationManagerResolver(accessTokens)
                .authenticationEntryPoint(unauthenticated)
                .accessDeniedHandler(forbidden))
        .authorizeHttpRequests(requests ->
            requests
                // Before every other rule: an operator working inside a restaurant reaches only
                // these lists, although their token carries the owner's role (KAN-349).
                .requestMatchers(OperatorAccessRules.SUPPORT_REQUESTS)
                .access(
                    AuthorizationManagers.allOf(
                        platformNetwork, operatorRole("OPERATOR_SUPPORT"), bothFactors()))
                .requestMatchers(OperatorAccessRules.SUPPORT_STEP_UP_REQUESTS)
                .access(
                    AuthorizationManagers.allOf(
                        platformNetwork, operatorRole("OPERATOR_SUPPORT"), recentCode()))
                // Each role by name, without the ladder, so that one can be left out alone.
                .requestMatchers(OperatorAccessRules.HANDOVER_REQUESTS)
                .access(
                    AuthorizationManagers.allOf(
                        platformNetwork,
                        AuthorityAuthorizationManager.hasAnyRole(
                            "OPERATOR_SUPPORT", "OPERATOR_BILLING", "OPERATOR_ADMIN"),
                        bothFactors()))
                .requestMatchers(OperatorAccessRules.BILLING_REQUESTS)
                .access(
                    AuthorizationManagers.allOf(
                        platformNetwork, operatorRole("OPERATOR_BILLING"), bothFactors()))
                .requestMatchers(OperatorAccessRules.BILLING_STEP_UP_REQUESTS)
                .access(
                    AuthorizationManagers.allOf(
                        platformNetwork, operatorRole("OPERATOR_BILLING"), recentCode()))
                .requestMatchers(OperatorAccessRules.ADMIN_REQUESTS)
                .access(
                    AuthorizationManagers.allOf(
                        platformNetwork, operatorRole("OPERATOR_ADMIN"), bothFactors()))
                .requestMatchers(OperatorAccessRules.ADMIN_STEP_UP_REQUESTS)
                .access(
                    AuthorizationManagers.allOf(
                        platformNetwork, operatorRole("OPERATOR_ADMIN"), recentCode()))
                .requestMatchers(OperatorAccessRules.BY_OPERATOR)
                .denyAll()
                // Before the public paths too: a paired device reaches only its kind's list, and
                // a person who entered their PIN on it only theirs, both only at its own location
                // (KAN-362, KAN-363).
                .requestMatchers(DeviceAccessRules.EVERY_DEVICE)
                .access(DeviceAccessRules::atItsLocation)
                .requestMatchers(DeviceAccessRules.TILL)
                .access(
                    AuthorizationManagers.allOf(
                        AuthorityAuthorizationManager.hasRole(DeviceKind.TILL.role()),
                        DeviceAccessRules::atItsLocation))
                .requestMatchers(DeviceAccessRules.KITCHEN)
                .access(
                    AuthorizationManagers.allOf(
                        AuthorityAuthorizationManager.hasRole(DeviceKind.KITCHEN.role()),
                        DeviceAccessRules::atItsLocation))
                .requestMatchers(DeviceAccessRules.ORDER_READER)
                .access(
                    AuthorizationManagers.allOf(
                        AuthorityAuthorizationManager.hasRole(DeviceKind.ORDER_READER.role()),
                        DeviceAccessRules::atItsLocation))
                .requestMatchers(DeviceAccessRules.PROGRAM)
                .access(
                    AuthorizationManagers.allOf(
                        AuthorityAuthorizationManager.hasAnyRole(
                            DeviceKind.TILL.role(),
                            DeviceKind.TILL_LINK.role(),
                            DeviceKind.ORDER_READER.role()),
                        DeviceAccessRules::atItsLocation))
                .requestMatchers(DeviceAccessRules.PERSON_ON_DEVICE)
                .access(DeviceAccessRules::atItsLocation)
                .requestMatchers(DeviceAccessRules.BY_DEVICE, DeviceAccessRules.BY_PERSON_ON_DEVICE)
                .denyAll()
                .requestMatchers(HEALTH_PATHS)
                .permitAll()
                .requestMatchers(API_DOCS_PATHS)
                .permitAll()
                .requestMatchers(HttpMethod.GET, SIGNING_KEY_PATHS)
                .permitAll()
                .requestMatchers(PLATFORM_AUTH_PATHS)
                .access(platformNetwork)
                .requestMatchers(PLATFORM_SECOND_STEP_PATHS)
                .access(
                    AuthorizationManagers.allOf(
                        platformNetwork,
                        AuthenticatedAuthorizationManager.authenticated(),
                        requiredFactors(FactorGrantedAuthority.PASSWORD_AUTHORITY)))
                .requestMatchers(HttpMethod.POST, PLATFORM_TENANT + "/operator-access")
                .access(
                    AuthorizationManagers.allOf(
                        platformNetwork,
                        AuthenticatedAuthorizationManager.authenticated(),
                        operatorRole("OPERATOR_SUPPORT"),
                        recentCode()))
                // A new printer's first broker login (KAN-293) replaces any login it had, so every
                // operator may give one, but only with a code entered just now.
                .requestMatchers(HttpMethod.POST, "/api/v1/platform/printers/*/broker-login")
                .access(
                    AuthorizationManagers.allOf(
                        platformNetwork,
                        AuthenticatedAuthorizationManager.authenticated(),
                        operatorRole("OPERATOR_SUPPORT"),
                        recentCode()))
                .requestMatchers(PLATFORM_STEP_UP_REQUESTS)
                .access(
                    AuthorizationManagers.allOf(
                        platformNetwork,
                        AuthenticatedAuthorizationManager.authenticated(),
                        operatorRole("OPERATOR_ADMIN"),
                        recentCode()))
                .requestMatchers(PLATFORM_ADMIN_REQUESTS)
                .access(
                    AuthorizationManagers.allOf(
                        platformNetwork,
                        AuthenticatedAuthorizationManager.authenticated(),
                        operatorRole("OPERATOR_ADMIN"),
                        requiredFactors(
                            FactorGrantedAuthority.PASSWORD_AUTHORITY,
                            AccessTokenConfiguration.TOTP_AUTHORITY)))
                .requestMatchers(PLATFORM_BILLING_REQUESTS)
                .access(
                    AuthorizationManagers.allOf(
                        platformNetwork,
                        AuthenticatedAuthorizationManager.authenticated(),
                        operatorRole("OPERATOR_BILLING"),
                        requiredFactors(
                            FactorGrantedAuthority.PASSWORD_AUTHORITY,
                            AccessTokenConfiguration.TOTP_AUTHORITY)))
                .requestMatchers(AccessTokenConfiguration.PLATFORM_PATHS)
                .access(
                    AuthorizationManagers.allOf(
                        platformNetwork,
                        AuthenticatedAuthorizationManager.authenticated(),
                        requiredFactors(
                            FactorGrantedAuthority.PASSWORD_AUTHORITY,
                            AccessTokenConfiguration.TOTP_AUTHORITY)))
                // Before the public paths, which also hold these: a guest needs no account, but
                // a signed-in caller must have verified their email (KAN-241).
                .requestMatchers(HttpMethod.POST, GUEST_CHECKOUT_PATHS)
                .access(guestOrVerifiedEmail())
                .requestMatchers(PUBLIC_API_PATHS)
                .permitAll()
                .requestMatchers(HttpMethod.POST, APP_SIGN_IN_PATHS)
                .permitAll()
                .requestMatchers(HttpMethod.GET, RESTAURANT_LOOKUP_PATH)
                .permitAll()
                .requestMatchers(HttpMethod.POST, RESTAURANT_LOOKUP_PATH)
                .permitAll()
                .requestMatchers(HttpMethod.GET, PUBLIC_API_READS)
                .permitAll()
                // Staff administration. Request bodies are bound and validated before method
                // security runs, so a caller without the role would otherwise see a 400 for a
                // bad body instead of a 403. The handlers keep the same rules with @PreAuthorize.
                .requestMatchers(HttpMethod.POST, OWNER_ONLY_CREATES)
                .hasRole("OWNER")
                .requestMatchers(HttpMethod.DELETE, OWNER_ONLY_DELETES)
                .hasRole("OWNER")
                .requestMatchers(HttpMethod.PUT, OWNER_ONLY_UPDATES)
                .hasRole("OWNER")
                .requestMatchers(ADMIN_PATHS)
                .hasRole("MANAGER")
                .requestMatchers(CUSTOMER_PATHS)
                .access(
                    AuthorizationManagers.allOf(
                        AuthorityAuthorizationManager.hasRole("CUSTOMER"), verifiedEmail()))
                .requestMatchers(WEBHOOK_PATHS)
                .permitAll()
                // Deny by default: the rest of the API needs a valid access token first. Each
                // handler then states its own rule with method security
                // (AuthorizationConfiguration),
                // and a test fails the build for a handler without one. A path with no handler
                // answers 404 to a signed-in caller.
                .requestMatchers(API_PATHS)
                .authenticated()
                .anyRequest()
                .denyAll())
        // After the access token is read, so a signed-in caller is also limited per user.
        .addFilterBefore(
            rateLimits.shared()
                ? new FailedAuthenticationRateLimitFilter(
                    rateLimits, problems, databaseBuckets.getObject())
                : new FailedAuthenticationRateLimitFilter(rateLimits, problems),
            BearerTokenAuthenticationFilter.class)
        .addFilterAfter(protection.rateLimits(), BearerTokenAuthenticationFilter.class)
        .build();
  }

  /**
   * Warns at production start when the operator routes are open to any address (KAN-242).
   *
   * @param platformAccess the operator routes' allowed networks
   * @return the warning, checked once the application is ready
   */
  @Bean
  @Profile("prod")
  PlatformNetworkWarning platformNetworkWarning(PlatformAccessProperties platformAccess) {
    return new PlatformNetworkWarning(platformAccess);
  }

  /**
   * Allows a request from one of the networks, or any request when there are none.
   *
   * @param networks the allowed ranges
   * @return the rule
   */
  static AuthorizationManager<RequestAuthorizationContext> fromNetworks(
      List<IpAddressMatcher> networks) {
    return (authentication, context) ->
        new AuthorizationDecision(
            networks.isEmpty()
                || networks.stream().anyMatch(network -> network.matches(context.getRequest())));
  }

  /**
   * Cross-origin rules: exact origins from configuration, credentials allowed, preflight cached.
   *
   * @param properties the configured origins and preflight cache time
   * @return the rules for every path
   */
  @Bean
  CorsConfigurationSource corsConfigurationSource(CorsProperties properties) {
    CorsConfiguration configuration = new CorsConfiguration();
    // CorsProperties accepts only exact scheme://host[:port] origins and stops startup on a
    // wildcard, so this list cannot allow any origin.
    configuration.setAllowedOrigins(properties.allowedOrigins()); // skipcq: JAVA-S1000
    configuration.setAllowedMethods(CORS_METHODS);
    configuration.setAllowedHeaders(CORS_REQUEST_HEADERS);
    configuration.setExposedHeaders(CORS_EXPOSED_HEADERS);
    configuration.setAllowCredentials(true);
    configuration.setMaxAge(properties.maxAge());
    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/**", configuration);
    return source;
  }

  /**
   * Requests for the documentation UI and the OpenAPI document.
   *
   * @return a matcher for the documentation paths
   */
  private static RequestMatcher docsRequests() {
    PathPatternRequestMatcher.Builder paths = PathPatternRequestMatcher.withDefaults();
    return new OrRequestMatcher(
        Arrays.stream(API_DOCS_PATHS).<RequestMatcher>map(paths::matcher).toList());
  }

  /**
   * Writes a Content-Security-Policy header on the requests the matcher selects.
   *
   * @param requests which requests get this policy
   * @param policy the policy
   * @return the header writer
   */
  private static DelegatingRequestMatcherHeaderWriter contentSecurityPolicy(
      RequestMatcher requests, String policy) {
    return new DelegatingRequestMatcherHeaderWriter(
        requests, new StaticHeadersWriter("Content-Security-Policy", policy));
  }

  /**
   * CSRF tokens for the browser app on every request but providers' webhooks, a paired device's
   * sign-in and an app's, which read no cookie for a forged request to ride on. A visitor in an app
   * needs none either, as long as the request carries no cookie.
   */
  // A webhook is proved by the provider's signature or agreed value, and a device or an app by what
  // is in the body, not by a session.
  @SuppressWarnings("java:S4502")
  private static void csrfExceptWebhooks(
      CsrfConfigurer<HttpSecurity> csrf, CsrfProperties cookies) {
    csrf.spa()
        .csrfTokenRepository(new CsrfCookies(cookies.oldCookieName()))
        .ignoringRequestMatchers(WEBHOOK_PATHS)
        .ignoringRequestMatchers(DEVICE_SIGN_IN_PATH, DEVICE_PAIRING_PATH, RESTAURANT_LOOKUP_PATH)
        .ignoringRequestMatchers(APP_SIGN_IN_PATHS)
        .ignoringRequestMatchers(STOP_OFFERS_PATH)
        .ignoringRequestMatchers(APP_VISITOR_REQUESTS);
  }

  /**
   * An operator role, with the role ladder, so an administrator passes a billing rule. Checked
   * here, before the request body is read, so a caller without the role gets 403 and not a 400 for
   * the body; the handlers keep the same rule with {@code @PreAuthorize}.
   */
  private static AuthorizationManager<RequestAuthorizationContext> operatorRole(String role) {
    AuthorityAuthorizationManager<RequestAuthorizationContext> manager =
        AuthorityAuthorizationManager.hasRole(role);
    manager.setRoleHierarchy(AuthorizationConfiguration.roleHierarchy());
    return manager;
  }

  /** Both sign-in factors, whenever the authenticator code was entered. */
  private static AuthorizationManager<RequestAuthorizationContext> bothFactors() {
    return requiredFactors(
        FactorGrantedAuthority.PASSWORD_AUTHORITY, AccessTokenConfiguration.TOTP_AUTHORITY);
  }

  /** Both factors, with the authenticator code entered within {@link #STEP_UP_WINDOW}. */
  private static AuthorizationManager<RequestAuthorizationContext> recentCode() {
    return AllRequiredFactorsAuthorizationManager.<RequestAuthorizationContext>builder()
        .requireFactor(factor -> factor.authority(FactorGrantedAuthority.PASSWORD_AUTHORITY))
        .requireFactor(factor ->
            factor.authority(AccessTokenConfiguration.TOTP_AUTHORITY).validDuration(STEP_UP_WINDOW))
        .build();
  }

  /**
   * A caller who proved they own their sign-in email (KAN-241). A refusal names the missing
   * authority, so {@link SecurityProblems} can tell the caller to verify rather than that they lack
   * permission.
   */
  private static AuthorizationManager<RequestAuthorizationContext> verifiedEmail() {
    return AuthorityAuthorizationManager.hasAuthority(
        AccessTokenConfiguration.EMAIL_VERIFIED_AUTHORITY);
  }

  /** A guest, who orders without an account, or a signed-in caller with a verified email. */
  private static AuthorizationManager<RequestAuthorizationContext> guestOrVerifiedEmail() {
    AuthenticationTrustResolver trust = new AuthenticationTrustResolverImpl();
    AuthorizationManager<RequestAuthorizationContext> verified = verifiedEmail();
    return (authentication, context) ->
        trust.isAnonymous(authentication.get())
            ? new AuthorizationDecision(true)
            : verified.authorize(authentication, context);
  }

  /**
   * Matches requests by method and path. The arguments are a method followed by its paths, then the
   * next method and its paths.
   */
  static RequestMatcher anyOf(Object... methodsAndPaths) {
    List<RequestMatcher> matchers = new ArrayList<>();
    HttpMethod method = null;
    for (Object item : methodsAndPaths) {
      if (item instanceof HttpMethod next) {
        method = next;
      } else {
        matchers.add(PathPatternRequestMatcher.withDefaults().matcher(method, (String) item));
      }
    }
    return new OrRequestMatcher(matchers);
  }

  /**
   * Spring Security's multi-factor check: the caller's token must prove every listed factor.
   *
   * @param authorities the factor authorities, such as {@code FACTOR_PASSWORD}
   * @return the check
   */
  private static AuthorizationManager<RequestAuthorizationContext> requiredFactors(
      String... authorities) {
    AllRequiredFactorsAuthorizationManager.Builder<RequestAuthorizationContext> factors =
        AllRequiredFactorsAuthorizationManager.builder();
    for (String authority : authorities) {
      factors.requireFactor(factor -> factor.authority(authority));
    }
    return factors.build();
  }
}
