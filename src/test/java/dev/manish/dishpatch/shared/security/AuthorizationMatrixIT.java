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

  /** A coupon that passes validation. */
  private static final String SAMPLE_COUPON =
      "{\"code\":\"SAVE10\",\"type\":\"PERCENTAGE\",\"percentOff\":10,"
          + "\"validFrom\":\"2027-01-01T00:00:00Z\"}";

  /** Owners and managers, who organize the menu. */
  private static final Set<Caller> MENU_EDITORS = EnumSet.of(Caller.MANAGER, Caller.OWNER);

  /** A new item that passes validation, in a category no tenant has. */
  private static final String SAMPLE_ITEM =
      "{\"categoryId\":\"" + UUID.randomUUID() + "\",\"name\":\"Dal\",\"price\":9.5}";

  /** An order that passes validation, for an item no tenant has. */
  private static final String SAMPLE_ORDER =
      "{\"fulfillment\":\"PICKUP\",\"paymentMethod\":\"ONLINE\",\"lines\":[{\"itemId\":\""
          + UUID.randomUUID()
          + "\",\"quantity\":1}]}";

  /** A pickup cart that passes validation, for an item no tenant has. */
  private static final String SAMPLE_CART =
      "{\"fulfillment\":\"PICKUP\",\"lines\":[{\"itemId\":\""
          + UUID.randomUUID()
          + "\",\"quantity\":1}]}";

  /** Managers and owners: everyone who runs a location. */
  private static final Set<Caller> MANAGERS = EnumSet.of(Caller.MANAGER, Caller.OWNER);

  private static final Set<Caller> OWNERS = EnumSet.of(Caller.OWNER);

  private static final Set<Caller> CUSTOMERS = EnumSet.of(Caller.CUSTOMER);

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
          new Endpoint(HttpMethod.GET, "/api/v1/audit-events", EnumSet.of(Caller.OWNER)),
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
          new Endpoint(HttpMethod.GET, "/api/v1/coupons", EnumSet.of(Caller.OWNER)),
          new Endpoint(HttpMethod.POST, "/api/v1/coupons", EnumSet.of(Caller.OWNER), SAMPLE_COUPON),
          new Endpoint(HttpMethod.GET, "/api/v1/coupons/{couponId}", EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/coupons/{couponId}",
              EnumSet.of(Caller.OWNER),
              SAMPLE_COUPON),
          new Endpoint(
              HttpMethod.POST, "/api/v1/coupons/{couponId}/archive", EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.POST, "/api/v1/coupons/{couponId}/restore", EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/orders",
              EnumSet.of(Caller.CUSTOMER, Caller.STAFF, Caller.MANAGER, Caller.OWNER)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/lookup",
              PUBLIC,
              "{\"orderNumber\":\"MS-1\",\"email\":\"guest@example.com\"}"),
          new Endpoint(HttpMethod.GET, "/api/v1/orders/lookup/{token}", PUBLIC),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/orders/{orderId}",
              EnumSet.of(Caller.CUSTOMER, Caller.STAFF, Caller.MANAGER, Caller.OWNER)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/payment",
              EnumSet.of(Caller.CUSTOMER, Caller.MANAGER, Caller.OWNER)),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/orders/{orderId}/refunds",
              EnumSet.of(Caller.MANAGER, Caller.OWNER)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/refunds",
              EnumSet.of(Caller.MANAGER, Caller.OWNER),
              "{\"kind\":\"FULL\",\"reason\":\"Cold food\"}"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/refunds/quote",
              EnumSet.of(Caller.MANAGER, Caller.OWNER),
              "{\"kind\":\"FULL\"}"),
          new Endpoint(HttpMethod.POST, "/webhooks/stripe/{locationId}", PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/menu/categories", MENU_EDITORS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/menu/categories", MENU_EDITORS, "{\"name\":\"Drinks\"}"),
          new Endpoint(HttpMethod.PATCH, "/api/v1/menu/categories/{categoryId}", MENU_EDITORS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/menu/categories/{categoryId}/archive", MENU_EDITORS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/menu/categories/{categoryId}/restore", MENU_EDITORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/menu/categories/order",
              MENU_EDITORS,
              "{\"categoryIds\":[]}"),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/menu/items",
              MENU_EDITORS,
              "?categoryId=" + UUID.randomUUID()),
          new Endpoint(HttpMethod.POST, "/api/v1/menu/items", MENU_EDITORS, SAMPLE_ITEM),
          new Endpoint(HttpMethod.PATCH, "/api/v1/menu/items/{itemId}", MENU_EDITORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/menu/items/{itemId}/availability",
              MENU_EDITORS,
              "{\"availability\":\"AVAILABLE\"}"),
          new Endpoint(HttpMethod.POST, "/api/v1/menu/items/{itemId}/archive", MENU_EDITORS),
          new Endpoint(HttpMethod.POST, "/api/v1/menu/items/{itemId}/restore", MENU_EDITORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/menu/items/order",
              MENU_EDITORS,
              "{\"categoryId\":\"" + UUID.randomUUID() + "\",\"itemIds\":[]}"),
          new Endpoint(HttpMethod.GET, "/api/v1/menu/items/{itemId}/locations", MENU_EDITORS),
          new Endpoint(
              HttpMethod.PUT, "/api/v1/menu/items/{itemId}/locations/{locationId}", MENU_EDITORS),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/menu/items/{itemId}/locations/{locationId}",
              MENU_EDITORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/menu/items/{itemId}/modifier-groups",
              MENU_EDITORS,
              "{\"groupIds\":[]}"),
          new Endpoint(HttpMethod.GET, "/api/v1/menu/modifier-groups", MENU_EDITORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/menu/modifier-groups",
              MENU_EDITORS,
              "{\"name\":\"Spice\",\"minChoices\":0,\"choices\":[]}"),
          new Endpoint(HttpMethod.PATCH, "/api/v1/menu/modifier-groups/{groupId}", MENU_EDITORS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/menu/modifier-groups/{groupId}/archive", MENU_EDITORS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/menu/modifier-groups/{groupId}/restore", MENU_EDITORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/menu/modifier-groups/{groupId}/choices",
              MENU_EDITORS,
              "{\"name\":\"Hot\"}"),
          new Endpoint(
              HttpMethod.PATCH,
              "/api/v1/menu/modifier-groups/{groupId}/choices/{choiceId}",
              MENU_EDITORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/menu/modifier-groups/{groupId}/choices/{choiceId}/archive",
              MENU_EDITORS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/menu/modifier-groups/{groupId}/locations", MENU_EDITORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/menu/modifier-groups/{groupId}/choices/{choiceId}/locations/{locationId}",
              MENU_EDITORS,
              "{\"available\":true}"),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/menu/modifier-groups/{groupId}/choices/{choiceId}/locations/{locationId}",
              MENU_EDITORS),
          new Endpoint(HttpMethod.GET, "/api/v1/locations/{locationId}/menu", PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/me/addresses", CUSTOMERS),
          new Endpoint(HttpMethod.POST, "/api/v1/me/addresses", CUSTOMERS),
          new Endpoint(HttpMethod.GET, "/api/v1/me/addresses/{addressId}", CUSTOMERS),
          new Endpoint(HttpMethod.PUT, "/api/v1/me/addresses/{addressId}", CUSTOMERS),
          new Endpoint(HttpMethod.DELETE, "/api/v1/me/addresses/{addressId}", CUSTOMERS),
          new Endpoint(HttpMethod.GET, "/api/v1/locations", PUBLIC),
          new Endpoint(HttpMethod.POST, "/api/v1/locations/{locationId}/delivery-check", PUBLIC),
          new Endpoint(
              HttpMethod.POST, "/api/v1/locations/{locationId}/cart-check", PUBLIC, SAMPLE_CART),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/orders",
              EnumSet.of(Caller.ANONYMOUS, Caller.CUSTOMER),
              SAMPLE_ORDER),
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
              MANAGERS));

  /** The codes the security filters and method security answer with. */
  private static final Set<String> SECURITY_REFUSALS =
      Set.of(
          SecurityErrorCode.UNAUTHENTICATED.name(),
          PlatformErrorCode.ACCESS_DENIED.name(),
          TenancyErrorCode.TENANT_MISMATCH.name());

  private static final Pattern PATH_VARIABLE = Pattern.compile("\\{[^}]+}");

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
        request(endpoint.method(), withIds(endpoint.path()) + query(endpoint))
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

  /** The query string a GET endpoint needs to pass validation, or none. */
  private static String query(Endpoint endpoint) {
    return endpoint.method() == HttpMethod.GET && endpoint.body().startsWith("?")
        ? endpoint.body()
        : "";
  }

  /** Fills each path variable, such as {@code {locationId}}, with a random id. */
  private static String withIds(String path) {
    return PATH_VARIABLE.matcher(path).replaceAll(match -> UUID.randomUUID().toString());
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
   * @param body the request body sent with any method but GET; for a GET, a query string starting
   *     with {@code ?} that the endpoint needs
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
