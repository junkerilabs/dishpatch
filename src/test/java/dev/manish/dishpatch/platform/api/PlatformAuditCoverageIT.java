package dev.manish.dishpatch.platform.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.infrastructure.DnsTxtRecords;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.FakeImageStore;
import dev.manish.dishpatch.support.OperatorSignInFlow;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Every platform endpoint that changes something records it (KAN-163): this calls each one and
 * reads the event back, then compares what it called with the handlers the application has, so a
 * new endpoint without an audit event fails here. Signing in and out ({@code /platform/auth}) is
 * left to {@code OperatorSignInIT}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresContainerConfiguration.class, FakeImageStore.Config.class})
class PlatformAuditCoverageIT {

  private static final String PLATFORM = "/api/v1/platform";
  private static final String TENANT = PLATFORM + "/tenants/{tenantId}";
  private static final String LOCATION = TENANT + "/locations/{locationId}";
  private static final String OPERATOR = PLATFORM + "/operators/{operatorId}";
  private static final String SIGN_IN = PLATFORM + "/auth/";

  /** Actions whose name and target say everything, so they keep no detail. */
  private static final Set<String> SELF_EXPLANATORY =
      Set.of(
          "TENANT_REACTIVATED",
          "DESIGN_REQUEST_DONE",
          "LOCATION_CATEGORIES_REORDERED",
          "USER_INVITATION_RESENT",
          "USER_INVITATION_REVOKED",
          "SECOND_FACTOR_RESET");

  private static final String FUTURE = "2090-01-01T00:00:00Z";

  @Autowired private MockMvc mvc;
  @Autowired private JsonMapper json;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private SchemaOwner schemaOwner;
  @Autowired private FakeImageStore pictures;

  // The actuator has a mapping of its own.
  @Autowired
  @Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping handlers;

  @MockitoBean private DnsTxtRecords dns;

  private final String password = TestData.password();
  private final Set<String> called = new TreeSet<>();
  private Operator admin;

  @BeforeEach
  void signInAdministrator() throws Exception {
    admin = operator(OperatorRole.ADMIN);
    new OperatorSignInFlow(mvc, json).signInFirstTime(admin.getEmail(), password);
  }

  @AfterEach
  void removeOperators() {
    schemaOwner.jdbc().sql("delete from platform_operators").update();
  }

  @Test
  void everyChangeOnThePlatform_isRecorded() throws Exception {
    changeOperators();
    changePlansAndFees();
    changeRestaurant();
    askForPrinterLogin();

    assertThat(called).isEqualTo(changingEndpoints());
    assertThat(actionsWithoutDetail()).isSubsetOf(SELF_EXPLANATORY);
    assertThat(allDetails()).noneMatch(detail -> detail.contains(password));
  }

  private void changeOperators() throws Exception {
    String invited =
        id(
            act(
                HttpMethod.POST,
                PLATFORM + "/operators",
                "OPERATOR_CREATED",
                """
                {"email": "%s", "name": "%s", "role": "SUPPORT"}
                """
                    .formatted(TestData.email(), TestData.fullName())));
    act(HttpMethod.POST, OPERATOR + "/invitation", "OPERATOR_INVITATION_RESENT", "", invited);

    Operator colleague = operator(OperatorRole.SUPPORT);
    new OperatorSignInFlow(mvc, json).signInFirstTime(colleague.getEmail(), password);
    String id = colleague.getId().toString();
    act(HttpMethod.POST, OPERATOR + "/revoke-sessions", "OPERATOR_SESSIONS_REVOKED", "", id);
    act(HttpMethod.POST, OPERATOR + "/disable", "OPERATOR_DISABLED", "", id);
    act(HttpMethod.POST, OPERATOR + "/enable", "OPERATOR_ENABLED", "", id);
    schemaOwner
        .jdbc()
        .sql(
            """
            update platform_operators
               set locked_until = now() + interval '1 hour', failed_login_count = 10
             where id = :id
            """)
        .param("id", colleague.getId())
        .update();
    act(HttpMethod.POST, OPERATOR + "/unlock", "OPERATOR_UNLOCKED", "", id);
    act(
        HttpMethod.POST,
        OPERATOR + "/password-reset",
        "OPERATOR_PASSWORD_RESET",
        "{\"newPassword\": \"%s\"}".formatted(TestData.password()),
        id);
    act(HttpMethod.DELETE, OPERATOR + "/totp", "OPERATOR_TOTP_RESET", "", id);
    act(
        HttpMethod.POST,
        OPERATOR + "/sign-in-reset",
        "OPERATOR_PASSWORD_RESET",
        "{\"authenticatorToo\": true}",
        id);

    // A wrong code is recorded too; the right one is in OperatorSignInIT.
    refused(
        PLATFORM + "/operators/me/recovery-codes",
        "OPERATOR_RECOVERY_CODE_REGENERATION_FAILED",
        "{\"code\": \"000000\"}");
    refused(
        PLATFORM + "/operators/me/password",
        "OPERATOR_PASSWORD_CHANGE_FAILED",
        """
        {"currentPassword": "%s", "newPassword": "%s", "code": "000000"}
        """
            .formatted(password, TestData.password()));
  }

  /**
   * Printing is off here, so the only answer an operator's printer login can get is a refusal for a
   * CPU id no restaurant added, which is recorded too (KAN-293).
   */
  private void askForPrinterLogin() throws Exception {
    assertThat(
            call(
                    HttpMethod.POST,
                    PLATFORM + "/printers/{cpuId}/broker-login",
                    "PRINTER_LOGIN_REFUSED",
                    "",
                    "0123456789AB")
                .getStatus())
        .isEqualTo(404);
  }

  private void changePlansAndFees() throws Exception {
    String terms = "{\"name\": \"Basic\", \"price\": \"%s\", \"currency\": \"USD\"}";
    String plan =
        id(
            act(
                HttpMethod.POST,
                PLATFORM + "/plans",
                "PLAN_CREATED",
                "{\"code\": \"p-%s\", \"terms\": %s}"
                    .formatted(TestData.hex(12), withTrial(terms.formatted("29.00")))));
    act(
        HttpMethod.PUT,
        PLATFORM + "/plans/{planId}",
        "PLAN_CHANGED",
        "{\"active\": true, \"terms\": %s}".formatted(withTrial(terms.formatted("39.00"))),
        plan);

    act(
        HttpMethod.PUT,
        PLATFORM + "/extras/{extra}",
        "EXTRA_OFFER_CHANGED",
        """
        {"monthlyPrice": "149.00", "setupFee": "199.00", "currency": "USD", "trialDays": 0}
        """,
        "CUSTOMER_APP");

    String tier =
        """
        {"currency": "NOK", "foodSubtotalFrom": "%s", "dishpatchFee": "1.00",
         "effectiveFrom": "%s"}
        """;
    String tierId =
        id(
            act(
                HttpMethod.POST,
                PLATFORM + "/fees/tiers",
                "PLATFORM_FEE_TIER_ADDED",
                tier.formatted(TestData.digits(2) + ".00", FUTURE)));
    act(
        HttpMethod.PUT,
        PLATFORM + "/fees/tiers/{id}",
        "PLATFORM_FEE_TIER_CHANGED",
        tier.formatted("1" + TestData.digits(3) + ".00", FUTURE),
        tierId);
    String rateId =
        id(
            act(
                HttpMethod.POST,
                PLATFORM + "/fees/processing-rates",
                "PROCESSING_RATE_ADDED",
                rate("NOK", "0.029")));
    act(
        HttpMethod.PUT,
        PLATFORM + "/fees/processing-rates/{id}",
        "PROCESSING_RATE_CHANGED",
        rate("NOK", "0.030"),
        rateId);
  }

  private void changeRestaurant() throws Exception {
    String tenant =
        id(
            act(
                HttpMethod.POST,
                PLATFORM + "/tenants",
                "TENANT_CREATED",
                "{\"slug\": \"c-%s\", \"name\": \"Covered\"}".formatted(TestData.hex(12))));
    act(HttpMethod.PUT, TENANT, "TENANT_RENAMED", "{\"name\": \"Renamed\"}", tenant);
    act(
        HttpMethod.PUT,
        TENANT + "/branding",
        "TENANT_BRANDING_CHANGED",
        "{\"brandColor\": \"#c0392b\"}",
        tenant);
    act(
        HttpMethod.PUT,
        TENANT + "/customer-app",
        "TENANT_APP_CHANGED",
        "{\"storeId\": \"com.momohouse.app\"}",
        tenant);
    changeLogo(tenant);
    act(
        HttpMethod.PUT,
        TENANT + "/site-design/look",
        "SITE_LOOK_CHANGED",
        """
        {"theme": "KAITO", "header": "MINIMAL", "top": "STILL_PHOTO", "footer": "COLUMNS"}
        """,
        tenant);
    act(
        HttpMethod.PUT,
        TENANT + "/site-design/sections",
        "SITE_SECTIONS_CHANGED",
        "{\"sections\": [{\"type\": \"REVIEWS\", \"enabled\": true}]}",
        tenant);
    changeHtmlBlock(tenant);
    changeScript(tenant);
    finishDesignRequest(tenant);
    restoreArchivedRecord(tenant);
    changeDomain(tenant);
    changeMembers(tenant);
    changeLocation(tenant);
    act(
        HttpMethod.POST,
        TENANT + "/operator-access",
        "OPERATOR_ACCESS_STARTED",
        "{\"reason\": \"x\"}",
        tenant);
    act(HttpMethod.POST, TENANT + "/suspend", "TENANT_SUSPENDED", "{\"reason\": \"x\"}", tenant);
    act(HttpMethod.POST, TENANT + "/reactivate", "TENANT_REACTIVATED", "", tenant);
    act(HttpMethod.POST, TENANT + "/archive", "TENANT_ARCHIVED", "{\"reason\": \"x\"}", tenant);
  }

  private void changeHtmlBlock(String tenant) throws Exception {
    String block = "{\"name\": \"%s\", \"width\": \"PAGE_COLUMN\", \"html\": \"<p>Hi</p>\"}";
    String blockId =
        act(
                HttpMethod.POST,
                TENANT + "/site-design/html-blocks",
                "SITE_HTML_BLOCK_ADDED",
                block.formatted("News"),
                tenant)
            .get("htmlBlocks")
            .get(0)
            .get("id")
            .asString();
    String path = TENANT + "/site-design/html-blocks/{blockId}";
    act(
        HttpMethod.PUT,
        path,
        "SITE_HTML_BLOCK_CHANGED",
        block.formatted("Newsletter"),
        tenant,
        blockId);
    act(HttpMethod.DELETE, path, "SITE_HTML_BLOCK_REMOVED", "", tenant, blockId);
  }

  private void changeScript(String tenant) throws Exception {
    String script =
        """
        {"name": "%s", "purpose": "Counts visits", "code": "<script>x()</script>",
         "placement": "HEAD", "pages": ["HOME"], "enabled": true, "reason": "Asked for"}
        """;
    String scriptId =
        act(
                HttpMethod.POST,
                TENANT + "/site-design/scripts",
                "SITE_SCRIPT_ADDED",
                script.formatted("Pixel"),
                tenant)
            .get("scripts")
            .get(0)
            .get("id")
            .asString();
    String path = TENANT + "/site-design/scripts/{scriptId}";
    act(HttpMethod.PUT, path, "SITE_SCRIPT_CHANGED", script.formatted("Counter"), tenant, scriptId);
    act(HttpMethod.POST, path + "/disable", "SITE_SCRIPT_SWITCHED_OFF", "", tenant, scriptId);
    act(HttpMethod.DELETE, path, "SITE_SCRIPT_REMOVED", "", tenant, scriptId);
  }

  private void changeLogo(String tenant) throws Exception {
    String ticket =
        mvc.perform(
                request(HttpMethod.POST, TENANT + "/branding/logo-uploads", tenant)
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token()))
                    .content("{\"contentType\": \"image/png\", \"bytes\": 50000}"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    String upload = json.readTree(ticket).get("publicId").asString();
    pictures.upload(upload, "image/png", 50_000, 400, 400);
    act(
        HttpMethod.PUT,
        TENANT + "/branding/logo",
        "TENANT_LOGO_CHANGED",
        "{\"publicId\": \"%s\"}".formatted(upload),
        tenant);
  }

  private void finishDesignRequest(String tenant) throws Exception {
    UUID request = UUID.randomUUID();
    schemaOwner
        .jdbc()
        .sql(
            """
            insert into design_requests (id, tenant_id, note, sent_by)
            values (?, ?, 'A warmer color', ?)
            """)
        .params(request, UUID.fromString(tenant), TestData.fullName())
        .update();
    act(
        HttpMethod.POST,
        TENANT + "/design-requests/{requestId}/done",
        "DESIGN_REQUEST_DONE",
        "",
        tenant,
        request);
  }

  private void restoreArchivedRecord(String tenant) throws Exception {
    UUID event = UUID.randomUUID();
    schemaOwner
        .jdbc()
        .sql(
            """
            insert into audit_events (id, tenant_id, action, outcome, created_at)
            values (?, ?, 'OLD_EVENT', 'SUCCESS', now() - interval '5 years')
            """)
        .params(event, UUID.fromString(tenant))
        .update();
    schemaOwner
        .jdbc()
        .sql("select archive_audit_events(interval '4 years', 1000)")
        .query(Integer.class)
        .single();
    act(
        HttpMethod.POST,
        TENANT + "/archived-records/{recordId}/restoration",
        "ARCHIVED_RECORD_RESTORED",
        "",
        tenant,
        event);
  }

  private void changeDomain(String tenant) throws Exception {
    JsonNode domain =
        act(
            HttpMethod.POST,
            TENANT + "/domains",
            "TENANT_DOMAIN_ADDED",
            "{\"domain\": \"%s.example.com\"}".formatted(TestData.hex(12)),
            tenant);
    given(dns.lookUp(anyString()))
        .willReturn(List.of(domain.get("verificationRecord").get("value").asString()));
    String path = TENANT + "/domains/{domainId}";
    act(HttpMethod.POST, path + "/verification", "TENANT_DOMAIN_VERIFIED", "", tenant, id(domain));
    act(HttpMethod.DELETE, path, "TENANT_DOMAIN_REMOVED", "", tenant, id(domain));
  }

  private void changeMembers(String tenant) throws Exception {
    String member =
        id(
            act(
                HttpMethod.POST,
                TENANT + "/members/invitations",
                "USER_INVITED",
                """
                {"email": "%s", "name": "%s", "role": "MANAGER"}
                """
                    .formatted(TestData.email(), TestData.fullName()),
                tenant));
    String path = TENANT + "/members/{userId}";
    act(HttpMethod.POST, path + "/invitation", "USER_INVITATION_RESENT", "", tenant, member);
    act(HttpMethod.PUT, path + "/role", "ROLE_GRANTED", "{\"role\": \"STAFF\"}", tenant, member);
    schemaOwner
        .jdbc()
        .sql(
            """
            insert into user_authenticators
                (id, tenant_id, user_id, secret_ciphertext, started_at, confirmed_at)
            select gen_random_uuid(), tenant_id, id, 'unused', now(), now()
            from users where id = cast(? as uuid)
            """)
        .param(member)
        .update();
    act(HttpMethod.DELETE, path + "/authenticator", "SECOND_FACTOR_RESET", "", tenant, member);
    act(HttpMethod.DELETE, path + "/invitation", "USER_INVITATION_REVOKED", "", tenant, member);
  }

  private void changeLocation(String tenant) throws Exception {
    String address =
        """
        {"line1": "1 Main St", "city": "New York", "region": "NY", "postalCode": "10001",
         "countryCode": "US"}\
        """;
    String location =
        id(
            act(
                HttpMethod.POST,
                TENANT + "/locations",
                "LOCATION_CREATED",
                """
                {"slug": "main", "name": "Main", "address": %s, "phone": "+12125550123",
                 "timeZone": "America/New_York", "currency": "USD", "orderPrefix": "MS-"}
                """
                    .formatted(address),
                tenant));
    act(
        HttpMethod.PUT,
        LOCATION,
        "LOCATION_UPDATED",
        """
        {"name": "Uptown", "address": %s, "phone": "+12125550199",
         "timeZone": "America/New_York", "taxRate": "0.08875", "restaurantFee": "1.50",
         "deliveryFee": "4.99", "minOrderAmount": "10.00", "preparationMinutes": 25,
         "lastOrderBufferMinutes": 30, "acceptsPickup": true, "acceptsDelivery": true,
         "acceptingOrders": true,
         "paymentMethods": {"online": true, "cashOnDelivery": false, "cashOnPickup": true},
         "tips": {"enabled": true, "percentages": [12, 18]}, "socialLinks": {},
         "sendOrderEmails": true, "autoAcceptOrders": true}
        """
            .formatted(address),
        tenant,
        location);
    changeCategories(tenant, location);
    changeLocationMoney(tenant, location);
    changeIntegrations(tenant, location);
    act(
        HttpMethod.PUT,
        LOCATION + "/device-limit",
        "DEVICE_LIMIT_CHANGED",
        "{\"limit\": 8}",
        tenant,
        location);
    act(HttpMethod.DELETE, LOCATION, "LOCATION_ARCHIVED", "", tenant, location);
    act(HttpMethod.POST, LOCATION + "/restore", "LOCATION_RESTORED", "", tenant, location);
  }

  private void changeIntegrations(String tenant, String location) throws Exception {
    String integration = LOCATION + "/integrations/{provider}";
    act(
        HttpMethod.PUT,
        integration,
        "INTEGRATION_CONNECTED",
        "{\"secrets\": {\"signingSecret\": \"%s\"}}".formatted(TestData.secret("", 43)),
        tenant,
        location,
        "DOORDASH");
    // Not everything is saved yet, so the test fails without calling DoorDash, and is recorded.
    act(
        HttpMethod.POST,
        integration + "/test",
        "INTEGRATION_TESTED",
        "",
        tenant,
        location,
        "DOORDASH");
    act(
        HttpMethod.DELETE,
        integration,
        "INTEGRATION_DISCONNECTED",
        "",
        tenant,
        location,
        "DOORDASH");
  }

  private void changeCategories(String tenant, String location) throws Exception {
    String categories = PLATFORM + "/location-categories";
    String name = "{\"name\": \"Cat %s\"}";
    String category =
        id(
            act(
                HttpMethod.POST,
                categories,
                "LOCATION_CATEGORY_CREATED",
                name.formatted(TestData.hex(8))));
    act(
        HttpMethod.PUT,
        categories + "/{categoryId}",
        "LOCATION_CATEGORY_RENAMED",
        name.formatted(TestData.hex(8)),
        category);
    act(
        HttpMethod.PUT,
        LOCATION + "/categories",
        "LOCATION_CATEGORIES_CHANGED",
        "{\"categoryIds\": [\"%s\"]}".formatted(category),
        tenant,
        location);
    String inUse =
        schemaOwner
            .jdbc()
            .sql("select id from location_categories where archived_at is null order by position")
            .query(String.class)
            .stream()
            .map("\"%s\""::formatted)
            .collect(Collectors.joining(", "));
    act(
        HttpMethod.PUT,
        categories + "/order",
        "LOCATION_CATEGORIES_REORDERED",
        "{\"categoryIds\": [%s]}".formatted(inUse));
    act(
        HttpMethod.POST,
        categories + "/{categoryId}/archive",
        "LOCATION_CATEGORY_ARCHIVED",
        "",
        category);
  }

  private void changeLocationMoney(String tenant, String location) throws Exception {
    String plan =
        schemaOwner
            .jdbc()
            .sql("select id from plans where active order by created_at desc fetch first row only")
            .query(String.class)
            .single();
    act(
        HttpMethod.PUT,
        LOCATION + "/billing",
        "LOCATION_BILLING_CHANGED",
        "{\"planId\": \"%s\", \"status\": \"ACTIVE\", \"note\": \"Paid by card\"}".formatted(plan),
        tenant,
        location);
    act(
        HttpMethod.PUT,
        LOCATION + "/extras/{extra}",
        "EXTRA_CHANGED",
        "{\"status\": \"ACTIVE\"}",
        tenant,
        location,
        "TILL");
    act(
        HttpMethod.PUT,
        TENANT + "/extras/{extra}",
        "EXTRA_CHANGED",
        "{\"status\": \"ACTIVE\"}",
        tenant,
        "CUSTOMER_APP");
    act(
        HttpMethod.PUT,
        LOCATION + "/fee-tiers",
        "LOCATION_FEE_TIERS_SET",
        """
        {"currency": "USD", "effectiveFrom": "%s",
         "tiers": [{"foodSubtotalFrom": "0.00", "dishpatchFee": "0.50"}]}
        """
            .formatted(FUTURE),
        tenant,
        location);
    String rates = LOCATION + "/processing-rates";
    String rate =
        id(
            act(
                HttpMethod.POST,
                rates,
                "PROCESSING_RATE_ADDED",
                rate("USD", "0.027"),
                tenant,
                location));
    act(
        HttpMethod.PUT,
        rates + "/{id}",
        "PROCESSING_RATE_CHANGED",
        rate("USD", "0.026"),
        tenant,
        location,
        rate);
    act(
        HttpMethod.PUT,
        LOCATION + "/fees",
        "LOCATION_FEE_PAYER_CHANGED",
        "{\"feePayer\": \"RESTAURANT\"}",
        tenant,
        location);
  }

  private static String rate(String currency, String rate) {
    String body =
        """
        {"currency": "%s", "paymentMethod": "card", "rate": "%s", "fixedFee": "0.30",
         "effectiveFrom": "%s"}
        """;
    return body.formatted(currency, rate, FUTURE);
  }

  private static String withTrial(String terms) {
    return terms.replace("}", ", \"trialDays\": 14}");
  }

  /** Calls an endpoint, checks that it worked and that the administrator's event is there. */
  private JsonNode act(
      HttpMethod method, String endpoint, String action, String content, Object... variables)
      throws Exception {
    MockHttpServletResponse response = call(method, endpoint, action, content, variables);
    assertThat(response.getStatus())
        .as("%s %s: %s", method, endpoint, response.getContentAsString())
        .isBetween(200, 299);
    String body = response.getContentAsString();
    return body.isEmpty() ? null : json.readTree(body);
  }

  private void refused(String endpoint, String action, String content) throws Exception {
    assertThat(call(HttpMethod.POST, endpoint, action, content).getStatus()).isBetween(400, 499);
  }

  private MockHttpServletResponse call(
      HttpMethod method, String endpoint, String action, String content, Object... variables)
      throws Exception {
    long before = recorded(action);
    MockHttpServletResponse response =
        mvc.perform(
                request(method, endpoint, variables)
                    .with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.IF_MATCH, "*")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token()))
                    .content(content))
            .andReturn()
            .getResponse();
    called.add("%s %s".formatted(method, endpoint));
    assertThat(recorded(action))
        .as("%s %s records %s: %s", method, endpoint, action, response.getContentAsString())
        .isEqualTo(before + 1);
    return response;
  }

  private String token() {
    return tokens
        .issueForOperator(admin.getId(), OperatorRole.ADMIN.tokenRoles(), Instant.now())
        .value();
  }

  /** What this administrator did without a detail, apart from actions on operators' accounts. */
  private Set<String> actionsWithoutDetail() {
    return Set.copyOf(
        schemaOwner
            .jdbc()
            .sql(
                """
                select distinct action from identity_audit_log
                 where actor_id = :actor and detail is null and action not like 'OPERATOR\\_%'
                """)
            .param("actor", admin.getId())
            .query(String.class)
            .list());
  }

  private List<String> allDetails() {
    return schemaOwner
        .jdbc()
        .sql("select detail from identity_audit_log where actor_id = :actor and detail is not null")
        .param("actor", admin.getId())
        .query(String.class)
        .list();
  }

  private long recorded(String action) {
    return schemaOwner
        .jdbc()
        .sql("select count(*) from identity_audit_log where action = :action and actor_id = :actor")
        .param("action", action)
        .param("actor", admin.getId())
        .query(Long.class)
        .single();
  }

  /** The platform handlers that are not reads, as the application registered them. */
  private Set<String> changingEndpoints() {
    Set<String> endpoints = new TreeSet<>();
    handlers
        .getHandlerMethods()
        .keySet()
        .forEach(mapping ->
            mapping.getPatternValues().stream()
                .filter(path -> path.startsWith("%s/".formatted(PLATFORM)))
                .filter(path -> !path.startsWith(SIGN_IN))
                // Signing an upload changes nothing; showing the picture does.
                .filter(path -> !path.endsWith("-uploads"))
                // A preview link shows a look without saving it.
                .filter(path -> !path.endsWith("/preview-links"))
                .forEach(path ->
                    mapping.getMethodsCondition().getMethods().stream()
                        .filter(method -> method != RequestMethod.GET)
                        .forEach(method -> endpoints.add("%s %s".formatted(method, path)))));
    return endpoints;
  }

  private static String id(JsonNode response) {
    return response.get("id").asString();
  }

  private Operator operator(OperatorRole role) {
    return operators.saveAndFlush(
        new Operator(
            TestData.email(), passwordEncoder.encode(password), TestData.fullName(), role));
  }
}
