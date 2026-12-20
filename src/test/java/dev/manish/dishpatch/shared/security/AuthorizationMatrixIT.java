package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.tenancy.TenancyErrorCode;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Every API endpoint called by every kind of caller, with the expected answer: let through to the
 * handler, or refused with 401 or 403 (KAN-68).
 *
 * <p>"Let through" means the security rules passed. The handler may still refuse the request, for
 * example an empty body or a user the token names but the database lacks, so the test tells the two
 * apart by the problem's code: only the security codes in {@link #SECURITY_REFUSALS} count as
 * refused. A new endpoint must be added to {@link #MATRIX}; {@link #matrix_listsEveryEndpoint()}
 * fails the build until it is.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuthorizationMatrixIT {

  /**
   * Who calls. Staff, managers and owners sign in with staff tokens, customers with customer ones.
   */
  enum Caller {
    ANONYMOUS,
    CUSTOMER,
    STAFF,
    MANAGER,
    OWNER,
    PLATFORM_OPERATOR
  }

  /** Anyone signed in to the tenant, or no one. An operator token is for platform routes only. */
  private static final Set<Caller> PUBLIC =
      EnumSet.complementOf(EnumSet.of(Caller.PLATFORM_OPERATOR));

  private static final Set<Caller> TENANT_ACCOUNTS =
      EnumSet.of(Caller.CUSTOMER, Caller.STAFF, Caller.MANAGER, Caller.OWNER);

  /** Managers and owners: everyone who runs a location. */
  private static final Set<Caller> MANAGERS = EnumSet.of(Caller.MANAGER, Caller.OWNER);

  private static final Set<Caller> OWNERS = EnumSet.of(Caller.OWNER);

  private static final Set<Caller> CUSTOMERS = EnumSet.of(Caller.CUSTOMER);

  private static final Set<Caller> OPERATORS = EnumSet.of(Caller.PLATFORM_OPERATOR);

  /**
   * Operator sign-in: open to no one signed in, and to operators. A tenant token sent there is
   * checked against the operators' keys, fails, and is refused.
   */
  private static final Set<Caller> OPERATOR_SIGN_IN =
      EnumSet.of(Caller.ANONYMOUS, Caller.PLATFORM_OPERATOR);

  private static final Pattern PATH_VARIABLE = Pattern.compile("\\{[^}]+}");

  /** The endpoints and who each one lets through. Everyone else gets 401 or 403. */
  private static final List<Endpoint> MATRIX =
      List.of(
          new Endpoint(HttpMethod.GET, "/api/v1/auth/csrf", PUBLIC),
          new Endpoint(HttpMethod.POST, "/api/v1/auth/register", PUBLIC),
          new Endpoint(HttpMethod.POST, "/api/v1/auth/login", PUBLIC),
          new Endpoint(HttpMethod.POST, "/api/v1/auth/refresh", PUBLIC),
          new Endpoint(HttpMethod.POST, "/api/v1/auth/logout", PUBLIC),
          new Endpoint(HttpMethod.POST, "/api/v1/auth/logout-all", TENANT_ACCOUNTS),
          new Endpoint(HttpMethod.POST, "/api/v1/auth/password/forgot", PUBLIC),
          new Endpoint(HttpMethod.POST, "/api/v1/auth/password/reset", PUBLIC),
          new Endpoint(HttpMethod.POST, "/api/v1/auth/password/change", TENANT_ACCOUNTS),
          new Endpoint(HttpMethod.POST, "/api/v1/auth/email/confirm", PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/me", TENANT_ACCOUNTS),
          new Endpoint(HttpMethod.PATCH, "/api/v1/me", TENANT_ACCOUNTS),
          new Endpoint(HttpMethod.POST, "/api/v1/me/email", TENANT_ACCOUNTS),
          new Endpoint(HttpMethod.GET, "/api/v1/audit-events", OWNERS),
          new Endpoint(HttpMethod.GET, "/api/v1/client-config", PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/branding", MANAGERS),
          new Endpoint(HttpMethod.PUT, "/api/v1/admin/branding", OWNERS),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/billing", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/auth/csrf", OPERATOR_SIGN_IN),
          new Endpoint(HttpMethod.POST, "/api/v1/platform/auth/login", OPERATOR_SIGN_IN),
          new Endpoint(HttpMethod.POST, "/api/v1/platform/auth/refresh", OPERATOR_SIGN_IN),
          new Endpoint(HttpMethod.POST, "/api/v1/platform/auth/logout", OPERATOR_SIGN_IN),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/plans", OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/tenants", OPERATORS),
          new Endpoint(HttpMethod.POST, "/api/v1/platform/tenants", OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}", OPERATORS),
          new Endpoint(HttpMethod.PUT, "/api/v1/platform/tenants/{tenantId}", OPERATORS),
          new Endpoint(HttpMethod.POST, "/api/v1/platform/tenants/{tenantId}/suspend", OPERATORS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/platform/tenants/{tenantId}/reactivate", OPERATORS),
          new Endpoint(HttpMethod.POST, "/api/v1/platform/tenants/{tenantId}/archive", OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}/branding", OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}/members", OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/members/invitations",
              OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/members/{userId}/invitation",
              OPERATORS),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/platform/tenants/{tenantId}/members/{userId}/invitation",
              OPERATORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/members/{userId}/role",
              OPERATORS),
          new Endpoint(HttpMethod.PUT, "/api/v1/platform/tenants/{tenantId}/branding", OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}/locations", OPERATORS),
          new Endpoint(HttpMethod.POST, "/api/v1/platform/tenants/{tenantId}/locations", OPERATORS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}/locations/archived", OPERATORS),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}",
              OPERATORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}",
              OPERATORS),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}",
              OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/restore",
              OPERATORS),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/integrations",
              OPERATORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/integrations/{provider}",
              OPERATORS,
              "{\"enabled\":false}"),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/integrations/{provider}",
              OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/integrations/{provider}"
                  + "/test",
              OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/location-categories", OPERATORS),
          new Endpoint(HttpMethod.POST, "/api/v1/platform/location-categories", OPERATORS),
          new Endpoint(
              HttpMethod.PUT, "/api/v1/platform/location-categories/{categoryId}", OPERATORS),
          new Endpoint(HttpMethod.PUT, "/api/v1/platform/location-categories/order", OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/location-categories/{categoryId}/archive",
              OPERATORS),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/categories",
              OPERATORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/categories",
              OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}/domains", OPERATORS),
          new Endpoint(HttpMethod.POST, "/api/v1/platform/tenants/{tenantId}/domains", OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/domains/{domainId}/verification",
              OPERATORS),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/platform/tenants/{tenantId}/domains/{domainId}",
              OPERATORS),
          new Endpoint(HttpMethod.POST, "/api/v1/platform/plans", OPERATORS),
          new Endpoint(HttpMethod.PUT, "/api/v1/platform/plans/{planId}", OPERATORS),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/billing",
              OPERATORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/billing",
              OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/users", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/users/{userId}", MANAGERS),
          new Endpoint(HttpMethod.POST, "/api/v1/admin/users/invitations", MANAGERS),
          new Endpoint(HttpMethod.PUT, "/api/v1/admin/users/{userId}/role", MANAGERS),
          new Endpoint(HttpMethod.PUT, "/api/v1/admin/users/{userId}/status", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/me/addresses", CUSTOMERS),
          new Endpoint(HttpMethod.POST, "/api/v1/me/addresses", CUSTOMERS),
          new Endpoint(HttpMethod.GET, "/api/v1/me/addresses/{addressId}", CUSTOMERS),
          new Endpoint(HttpMethod.PUT, "/api/v1/me/addresses/{addressId}", CUSTOMERS),
          new Endpoint(HttpMethod.DELETE, "/api/v1/me/addresses/{addressId}", CUSTOMERS),
          new Endpoint(HttpMethod.GET, "/api/v1/locations", PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/location-categories", PUBLIC),
          new Endpoint(HttpMethod.POST, "/api/v1/locations/{locationId}/delivery-check", PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/locations/{locationId}/announcements", PUBLIC),
          new Endpoint(
              HttpMethod.GET, "/api/v1/admin/locations/{locationId}/announcements", MANAGERS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/admin/locations/{locationId}/announcements", MANAGERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/locations/{locationId}/announcements/{announcementId}",
              MANAGERS),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/admin/locations/{locationId}/announcements/{announcementId}",
              MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/locations/{locationId}", PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/locations", MANAGERS),
          new Endpoint(HttpMethod.POST, "/api/v1/admin/locations", OWNERS),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/locations/{locationId}", MANAGERS),
          new Endpoint(HttpMethod.PUT, "/api/v1/admin/locations/{locationId}", MANAGERS),
          new Endpoint(HttpMethod.DELETE, "/api/v1/admin/locations/{locationId}", OWNERS),
          new Endpoint(HttpMethod.PUT, "/api/v1/admin/locations/{locationId}/hours", MANAGERS),
          new Endpoint(HttpMethod.POST, "/api/v1/admin/locations/{locationId}/closure", MANAGERS),
          new Endpoint(HttpMethod.DELETE, "/api/v1/admin/locations/{locationId}/closure", MANAGERS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/admin/locations/{locationId}/maps-config", MANAGERS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/admin/locations/{locationId}/image-uploads", MANAGERS),
          new Endpoint(HttpMethod.PUT, "/api/v1/admin/locations/{locationId}/image", MANAGERS),
          new Endpoint(HttpMethod.DELETE, "/api/v1/admin/locations/{locationId}/image", MANAGERS),
          new Endpoint(HttpMethod.POST, "/api/v1/admin/locations/{locationId}/geocode", MANAGERS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/admin/locations/{locationId}/delivery-zones", MANAGERS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/admin/locations/{locationId}/delivery-zones", MANAGERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/locations/{locationId}/delivery-zones/{zoneId}",
              MANAGERS),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/admin/locations/{locationId}/delivery-zones/{zoneId}",
              MANAGERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/locations/{locationId}/special-hours/{date}",
              MANAGERS),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/admin/locations/{locationId}/special-hours/{date}",
              MANAGERS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/staff", EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/staff/{userId}",
              EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/locations/{locationId}/staff/{userId}",
              EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.GET, "/api/v1/users/{userId}/locations", EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/payment",
              EnumSet.of(Caller.CUSTOMER, Caller.MANAGER, Caller.OWNER)),
          new Endpoint(HttpMethod.POST, "/webhooks/stripe/{locationId}", PUBLIC),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/integrations",
              EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/integrations/{provider}",
              EnumSet.of(Caller.OWNER),
              "{\"enabled\":false}"),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/locations/{locationId}/integrations/{provider}",
              EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/integrations/{provider}/test",
              EnumSet.of(Caller.OWNER)));

  /** The codes the security filters and method security answer with. */
  private static final Set<String> SECURITY_REFUSALS =
      Set.of(
          SecurityErrorCode.UNAUTHENTICATED.name(),
          PlatformErrorCode.ACCESS_DENIED.name(),
          TenancyErrorCode.TENANT_MISMATCH.name());

  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;

  @Autowired
  @Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping handlers;

  private String slug;
  private UUID tenantId;

  @BeforeAll
  void createTenant() {
    slug = "t-" + UUID.randomUUID();
    tenantId = UUID.randomUUID();
    JdbcClient.create(dataSource)
        .sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(tenantId, slug, slug)
        .update();
  }

  Stream<Arguments> cases() {
    return MATRIX.stream()
        .flatMap(endpoint -> Arrays.stream(Caller.values()).map(c -> Arguments.of(endpoint, c)));
  }

  @ParameterizedTest(name = "{0} as {1}")
  @MethodSource("cases")
  void caller_isLetThroughOnlyWhenTheMatrixSaysSo(Endpoint endpoint, Caller caller)
      throws Exception {
    MockHttpServletResponse response =
        mvc.perform(call(endpoint, caller)).andReturn().getResponse();
    String answer = response.getStatus() + " " + code(response);

    if (endpoint.allowed().contains(caller)) {
      assertThat(SECURITY_REFUSALS)
          .as("%s as %s should be let through, got %s", endpoint, caller, answer)
          .doesNotContain(code(response));
    } else {
      assertThat(SECURITY_REFUSALS)
          .as("%s as %s should be refused, got %s", endpoint, caller, answer)
          .contains(code(response));
    }
  }

  @Test
  void matrix_listsEveryEndpoint() {
    Set<String> served = new TreeSet<>();
    handlers
        .getHandlerMethods()
        .forEach((info, method) -> {
          if (!method.getBeanType().getPackageName().startsWith("dev.manish.dishpatch")) {
            return;
          }
          for (String path : info.getPatternValues()) {
            for (var verb : info.getMethodsCondition().getMethods()) {
              served.add(verb.name() + " " + path);
            }
          }
        });
    Set<String> listed = new TreeSet<>();
    MATRIX.forEach(endpoint -> listed.add(endpoint.toString()));

    assertThat(listed).as("Add each new endpoint to the matrix").isEqualTo(served);
  }

  private MockHttpServletRequestBuilder call(Endpoint endpoint, Caller caller) {
    MockHttpServletRequestBuilder request =
        request(endpoint.method(), endpoint.path(), pathVariables(endpoint))
            .header("X-Tenant", slug);
    if (endpoint.method() != HttpMethod.GET) {
      boolean patch = endpoint.method() == HttpMethod.PATCH;
      request
          .contentType(
              patch
                  ? MediaType.valueOf("application/merge-patch+json")
                  : MediaType.APPLICATION_JSON)
          .header(HttpHeaders.IF_MATCH, "\"0\"")
          .content(endpoint.body());
    }
    return switch (caller) {
      case ANONYMOUS -> request.with(csrf());
      case PLATFORM_OPERATOR ->
          bearer(request, tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR")));
      case CUSTOMER ->
          bearer(
              request,
              tokens.issueForTenant(
                  TokenAudience.CUSTOMER, UUID.randomUUID(), tenantId, List.of("CUSTOMER")));
      case STAFF, MANAGER, OWNER ->
          bearer(
              request,
              tokens.issueForTenant(
                  TokenAudience.STAFF, UUID.randomUUID(), tenantId, List.of(caller.name())));
    };
  }

  /**
   * A value for each path variable: a known provider for {@code {provider}}, so method security is
   * reached rather than a type mismatch, and a random id for the rest, such as {@code
   * {locationId}}, for which no row exists.
   */
  private static Object[] pathVariables(Endpoint endpoint) {
    return PATH_VARIABLE
        .matcher(endpoint.path())
        .results()
        .map(match -> "{provider}".equals(match.group()) ? "STRIPE" : UUID.randomUUID())
        .toArray();
  }

  private static String code(MockHttpServletResponse response) throws Exception {
    String body = response.getContentAsString();
    if (body.isEmpty() || !body.startsWith("{")) {
      return "";
    }
    JsonNode code = JsonMapper.shared().readTree(body).get("code");
    return code == null ? "" : code.asString();
  }

  private static MockHttpServletRequestBuilder bearer(
      MockHttpServletRequestBuilder request, IssuedAccessToken token) {
    return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token.value());
  }

  /**
   * One endpoint, the callers it lets through, and a request body that passes its validation. Bean
   * validation runs before method security, so a body that fails it would answer 400 to every
   * caller and hide the role check; an endpoint that needs fields gets a sample body with them.
   *
   * @param method the HTTP method
   * @param path the path pattern as the handler mapping lists it
   * @param allowed the callers the security rules let through
   * @param body the request body sent with any method but GET
   */
  record Endpoint(HttpMethod method, String path, Set<Caller> allowed, String body) {

    Endpoint(HttpMethod method, String path, Set<Caller> allowed) {
      this(method, path, allowed, "{}");
    }

    @Override
    public String toString() {
      return method.name() + " " + path;
    }
  }
}
