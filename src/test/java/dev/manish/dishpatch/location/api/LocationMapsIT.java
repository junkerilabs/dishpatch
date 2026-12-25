package dev.manish.dishpatch.location.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.manish.dishpatch.location.application.GeocodeCleanup.ExpiredGeocodes;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * Google Maps for the staff screens (KAN-147), with Google's Geocoding API stubbed by a local HTTP
 * server, so the real client, its timeouts and its retries run.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class LocationMapsIT {

  private static final String ADMIN = "/api/v1/admin/locations";
  private static final String SERVER_KEY = TestData.secret("AIza", 35);
  private static final String BROWSER_KEY = TestData.secret("AIza", 35);

  /** A whole answer from Google, not only the fields the lookup reads. */
  private static final String FOUND =
      """
      {"status": "OK", "results": [{
        "address_components": [{"long_name": "10001", "short_name": "10001",
                                "types": ["postal_code"]}],
        "formatted_address": "421 8th Ave, New York, NY 10001, USA",
        "geometry": {
          "location": {"lat": 40.7506, "lng": -73.9972},
          "location_type": "ROOFTOP",
          "viewport": {"northeast": {"lat": 40.7519, "lng": -73.9958},
                       "southwest": {"lat": 40.7492, "lng": -73.9985}}},
        "place_id": "ChIJexample", "plus_code": {"global_code": "87G8Q223+66"},
        "types": ["street_address"]}]}
      """;

  private static HttpServer google;
  private static final Queue<Reply> REPLIES = new ConcurrentLinkedQueue<>();
  private static final List<String> QUERIES = new CopyOnWriteArrayList<>();

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenants;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;
  @Autowired private ExpiredGeocodes expiredGeocodes;

  private Tenant tenant;

  @BeforeAll
  static void startGoogle() throws IOException {
    google = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    google.createContext("/maps/api/geocode/json", LocationMapsIT::answer);
    // One thread per request, so a slow answer the client gave up on blocks no later test.
    google.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    google.start();
  }

  @AfterAll
  static void stopGoogle() {
    google.stop(0);
  }

  @DynamicPropertySource
  static void googleSettings(DynamicPropertyRegistry registry) {
    registry.add(
        "spring.http.serviceclient.google-maps.base-url",
        () -> "http://localhost:%d".formatted(google.getAddress().getPort()));
    registry.add("spring.http.serviceclient.google-maps.read-timeout", () -> "300ms");
    registry.add("dishpatch.location.maps.server-key", () -> SERVER_KEY);
    registry.add("dishpatch.location.maps.browser-key", () -> BROWSER_KEY);
  }

  @BeforeEach
  void setUp() {
    tenant = tenants.save(new Tenant("maps-%s".formatted(UUID.randomUUID()), "Maps"));
    REPLIES.clear();
    QUERIES.clear();
  }

  @Test
  void mapsConfig_givesStaffTheBrowserKeyOnly() throws Exception {
    String id = create();

    asManagerOf(id, get("%s/%s/maps-config".formatted(ADMIN, id)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.browserKey").value(BROWSER_KEY));
  }

  @Test
  void mapsConfig_unknownLocation_isNotFound() throws Exception {
    as("OWNER", get("%s/%s/maps-config".formatted(ADMIN, UUID.randomUUID())))
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
  }

  @Test
  void managerOfAnotherLocation_isRefusedThisLocationsMap() throws Exception {
    String id = create();
    String elsewhere =
        TestLocations.insert(JdbcClient.create(dataSource), tenant.getId()).toString();

    for (MockHttpServletRequestBuilder request :
        List.of(
            get("%s/%s/maps-config".formatted(ADMIN, id)),
            post("%s/%s/geocode".formatted(ADMIN, id)))) {
      asManagerOf(elsewhere, request)
          .andExpect(status().isForbidden())
          .andExpect(matchesContract())
          .andExpect(jsonPath("$.code").value("LOCATION_NOT_ASSIGNED"));
    }
    assertThat(QUERIES).isEmpty();
    as("OWNER", get("%s/%s/maps-config".formatted(ADMIN, id)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.browserKey").value(BROWSER_KEY));
  }

  @Test
  void geocode_savesThePointAndTheSecondLookupUsesTheStoredAnswer() throws Exception {
    String id = create();
    REPLIES.add(Reply.ok(FOUND));

    asManagerOf(id, post("%s/%s/geocode".formatted(ADMIN, id)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.latitude").value("40.7506"))
        .andExpect(jsonPath("$.longitude").value("-73.9972"));
    asManagerOf(id, post("%s/%s/geocode".formatted(ADMIN, id))).andExpect(status().isOk());

    assertThat(QUERIES).hasSize(1);
    assertThat(QUERIES.getFirst())
        .contains("address=1%20main%20st%2C%20new%20york%2C%20ny%2010001%2C%20us")
        .contains("key=%s".formatted(SERVER_KEY));
    assertThat(auditActions(id))
        .containsExactly("LOCATION_CREATED", "LOCATION_GEOCODED", "LOCATION_GEOCODED");
    asManagerOf(id, get("%s/%s".formatted(ADMIN, id)))
        .andExpect(jsonPath("$.latitude").value("40.7506"));
  }

  @Test
  void geocode_nothingFound_isUnprocessableAndIsStoredToo() throws Exception {
    String id = create();
    REPLIES.add(Reply.ok("{\"status\": \"ZERO_RESULTS\", \"results\": []}"));

    asManagerOf(id, post("%s/%s/geocode".formatted(ADMIN, id)))
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("ADDRESS_NOT_FOUND"));
    asManagerOf(id, post("%s/%s/geocode".formatted(ADMIN, id)))
        .andExpect(status().isUnprocessableContent());

    assertThat(QUERIES).hasSize(1);
  }

  @Test
  void geocode_googleBusyOrFailing_isRetriedWithBackoff() throws Exception {
    REPLIES.add(new Reply(500, "{}", Duration.ZERO));
    REPLIES.add(Reply.ok("{\"status\": \"UNKNOWN_ERROR\"}"));
    REPLIES.add(Reply.ok(FOUND));
    String id = create();

    asManagerOf(id, post("%s/%s/geocode".formatted(ADMIN, id)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.latitude").value("40.7506"));

    assertThat(QUERIES).hasSize(3);
  }

  @Test
  void geocode_googleTooSlowEveryTime_isBadGatewayAfterThreeTries() throws Exception {
    String id = create();
    for (int i = 0; i < 3; i++) {
      REPLIES.add(new Reply(200, FOUND, Duration.ofSeconds(1)));
    }

    asManagerOf(id, post("%s/%s/geocode".formatted(ADMIN, id)))
        .andExpect(status().isBadGateway())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("MAPS_UNAVAILABLE"))
        .andExpect(jsonPath("$.detail").value("Google Maps could not be reached"));

    assertThat(QUERIES).hasSize(3);
  }

  @Test
  void geocode_keyRefused_isBadGatewayWithoutRetryOrTheKey() throws Exception {
    String id = create();
    REPLIES.add(
        Reply.ok(
            """
            {"status": "REQUEST_DENIED", "error_message": "The key %s is invalid."}
            """
                .formatted(SERVER_KEY)));

    MvcResult result =
        asManagerOf(id, post("%s/%s/geocode".formatted(ADMIN, id)))
            .andExpect(status().isBadGateway())
            .andExpect(jsonPath("$.code").value("MAPS_UNAVAILABLE"))
            .andReturn();

    assertThat(result.getResponse().getContentAsString()).doesNotContain(SERVER_KEY);
    assertThat(QUERIES).hasSize(1);
  }

  @Test
  void cleanup_removesAnswersOlderThanTheLifetimeOnly() throws Exception {
    String id = create();
    REPLIES.add(Reply.ok(FOUND));
    asManagerOf(id, post("%s/%s/geocode".formatted(ADMIN, id))).andExpect(status().isOk());

    expiredGeocodes.removeOlderThanLifetime(Instant.now());
    assertThat(storedAnswers()).isEqualTo(1);

    expiredGeocodes.removeOlderThanLifetime(Instant.now().plus(Duration.ofDays(31)));
    assertThat(storedAnswers()).isZero();
  }

  @Test
  void storedAnswer_pastItsLifetime_isLookedUpAgain() throws Exception {
    String id = create();
    REPLIES.add(Reply.ok(FOUND));
    REPLIES.add(Reply.ok(FOUND));
    asManagerOf(id, post("%s/%s/geocode".formatted(ADMIN, id))).andExpect(status().isOk());
    JdbcClient.create(dataSource)
        .sql("update geocoded_addresses set geocoded_at = ? where tenant_id = ?")
        .params(OffsetDateTime.now(ZoneOffset.UTC).minusDays(31), tenant.getId())
        .update();

    asManagerOf(id, post("%s/%s/geocode".formatted(ADMIN, id))).andExpect(status().isOk());

    assertThat(QUERIES).hasSize(2);
  }

  private static void answer(HttpExchange exchange) throws IOException {
    QUERIES.add(exchange.getRequestURI().getRawQuery());
    Reply reply = REPLIES.poll();
    if (reply == null) {
      reply = new Reply(500, "{}", Duration.ZERO);
    }
    try {
      Thread.sleep(reply.delay());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    try (OutputStream out = exchange.getResponseBody()) {
      exchange.sendResponseHeaders(reply.status(), body.length);
      out.write(body);
    } catch (IOException e) {
      // The client gave up waiting; nothing to send.
    }
  }

  private long storedAnswers() {
    return JdbcClient.create(dataSource)
        .sql("select count(*) from geocoded_addresses where tenant_id = ?")
        .param(tenant.getId())
        .query(Long.class)
        .single();
  }

  private String create() throws Exception {
    MvcResult result =
        as(
                "OWNER",
                post(ADMIN)
                    .content(
                        """
                        {"slug": "main", "name": "Main Street",
                         "address": {"line1": "1 Main St", "city": "New York", "region": "NY",
                                     "postalCode": "10001", "countryCode": "US"},
                         "phone": "+12125550123", "timeZone": "America/New_York",
                         "currency": "USD", "orderPrefix": "MS-"}
                        """))
            .andExpect(status().isCreated())
            .andReturn();
    return json.readTree(result.getResponse().getContentAsString()).get("id").asString();
  }

  /** A manager who works at the location (BR-007). */
  private ResultActions asManagerOf(String locationId, MockHttpServletRequestBuilder request)
      throws Exception {
    return as(
        "MANAGER",
        TestStaff.assignedTo(
            JdbcClient.create(dataSource), tenant.getId(), UUID.fromString(locationId)),
        request);
  }

  /** A caller in no location: owners act at every one, a manager at none (BR-007). */
  private ResultActions as(String role, MockHttpServletRequestBuilder request) throws Exception {
    return as(role, UUID.randomUUID(), request);
  }

  private ResultActions as(String role, UUID userId, MockHttpServletRequestBuilder request)
      throws Exception {
    String token =
        tokens
            .issueForTenant(TokenAudience.STAFF, userId, tenant.getId(), List.of(role), true)
            .value();
    return mvc.perform(
        request
            .header("X-Tenant", tenant.getSlug())
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token))
            .contentType(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  private List<String> auditActions(String locationId) {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select action from audit_events where target_type = 'location' and target_id = :id
            order by created_at, id
            """)
        .param("id", locationId)
        .query(String.class)
        .list();
  }

  /** One stubbed answer from Google. */
  private record Reply(int status, String body, Duration delay) {

    static Reply ok(String body) {
      return new Reply(200, body, Duration.ZERO);
    }
  }
}
