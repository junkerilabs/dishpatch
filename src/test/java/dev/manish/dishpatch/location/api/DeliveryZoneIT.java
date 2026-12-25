package dev.manish.dishpatch.location.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.location.application.DeliveryZones;
import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.GoogleGeocoding;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.time.DayOfWeek;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.json.JsonMapper;

/** Delivery zones and the storefront's delivery check against PostGIS (KAN-79). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class DeliveryZoneIT {

  // The location sits at Times Square; one degree of latitude is about 111.2 km.
  private static final double LAT = 40.7580;
  private static final double LNG = -73.9855;

  // A square around the location, about 2.2 km a side, and a smaller one inside it.
  private static final String MIDTOWN =
      """
      [{"latitude": 40.748, "longitude": -73.998}, {"latitude": 40.748, "longitude": -73.973},
       {"latitude": 40.768, "longitude": -73.973}, {"latitude": 40.768, "longitude": -73.998}]
      """;
  private static final String SQUARE =
      """
      [{"latitude": 40.755, "longitude": -73.990}, {"latitude": 40.755, "longitude": -73.980},
       {"latitude": 40.761, "longitude": -73.980}, {"latitude": 40.761, "longitude": -73.990}]
      """;

  // The location's address, as a customer would send it.
  private static final String ADDRESS =
      """
      {"line1": "1501 Broadway", "city": "New York", "region": "NY",
       "postalCode": "10036", "countryCode": "US"}
      """;

  private static final String PAYMENT = ", \"paymentMethod\": \"ONLINE\"";

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenants;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  @Autowired private DeliveryZones deliveryZones;

  @MockitoBean private GoogleGeocoding google;

  private Tenant tenant;
  private String location;
  private String visitor;

  @DynamicPropertySource
  static void mapsSettings(DynamicPropertyRegistry registry) {
    String serverKey = TestData.secret("AIza", 35);
    registry.add("dishpatch.location.maps.server-key", () -> serverKey);
    // A small restaurant budget so the budget test reaches it; each test has its own restaurant.
    registry.add("dishpatch.location.maps.daily-tenant-budget", () -> "3");
    // The same for one visitor (KAN-167); each test comes from its own address.
    registry.add("dishpatch.location.maps.daily-client-budget", () -> "6");
  }

  @BeforeEach
  void setUp() throws Exception {
    visitor = TestData.publicIpv4();
    deliveringRestaurant();
  }

  private void deliveringRestaurant() throws Exception {
    tenant = tenants.save(new Tenant("zones-%s".formatted(UUID.randomUUID()), "Zones"));
    location = createLocation();
    JdbcClient.create(dataSource)
        .sql(
            """
            update locations set accepts_delivery = true, delivery_fee = 5.00,
             min_order_amount = 15.00, point = ST_SetSRID(ST_MakePoint(?, ?), 4326)
             where id = ?
            """)
        .params(LNG, LAT, UUID.fromString(location))
        .update();
  }

  @Test
  void create_areaZone_storesItsCornersAndAuditsIt() throws Exception {
    MvcResult result =
        asManager(post(zones()).content(area("Midtown", MIDTOWN, "3.50", null)))
            .andExpect(status().isCreated())
            .andExpect(matchesContract())
            .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
            .andExpect(jsonPath("$.kind").value("AREA"))
            .andExpect(jsonPath("$.boundary.length()").value(4))
            .andExpect(jsonPath("$.boundary[0].latitude").value("40.748"))
            .andExpect(jsonPath("$.deliveryFee").value("3.50"))
            .andExpect(jsonPath("$.radiusMeters").doesNotExist())
            .andReturn();
    String id = idOf(result);

    assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION)).endsWith(zone(id));
    assertThat(auditActions(id)).containsExactly("DELIVERY_ZONE_CREATED");
  }

  @Test
  void list_updateAndDelete_changeTheZonesWithIfMatch() throws Exception {
    String id = idOf(create(radius("Nearby", 1000, null)));
    create(area("Midtown", MIDTOWN, null, null));

    asManager(get(zones()))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$[0].name").value("Midtown"))
        .andExpect(jsonPath("$[1].name").value("Nearby"))
        .andExpect(jsonPath("$[1].radiusMeters").value(1000));

    asManager(put(zone(id)).content(radius("Nearby", 1500, "2.00")))
        .andExpect(status().isPreconditionRequired());
    asManager(
            put(zone(id))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(radius("Nearby", 1500, "2.00")))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.radiusMeters").value(1500))
        .andExpect(jsonPath("$.deliveryFee").value("2.00"));

    asManager(delete(zone(id))).andExpect(status().isNoContent());
    asManager(delete(zone(id))).andExpect(status().isNotFound()).andExpect(matchesContract());
    assertThat(auditActions(id))
        .containsExactly("DELIVERY_ZONE_CREATED", "DELIVERY_ZONE_UPDATED", "DELIVERY_ZONE_DELETED");
  }

  @Test
  void create_takenName_isConflict() throws Exception {
    create(radius("Nearby", 1000, null));

    asManager(post(zones()).content(radius("Nearby", 2000, null)))
        .andExpect(status().isConflict())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("DELIVERY_ZONE_NAME_TAKEN"));
  }

  @Test
  void create_pastTheLimit_isConflict() throws Exception {
    for (int i = 0; i < 20; i++) {
      create(radius("Zone %d".formatted(i), 100 + i, null));
    }

    asManager(post(zones()).content(radius("One too many", 500, null)))
        .andExpect(status().isConflict())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("DELIVERY_ZONE_LIMIT_REACHED"));
  }

  @Test
  void create_shapeThatDoesNotMatchItsKind_isInvalid() throws Exception {
    String crossed =
        """
        [{"latitude": 1, "longitude": 1}, {"latitude": 2, "longitude": 2},
         {"latitude": 1, "longitude": 2}, {"latitude": 2, "longitude": 1}]
        """;
    String sameCorner =
        """
        [{"latitude": 1, "longitude": 1}, {"latitude": 1, "longitude": 1},
         {"latitude": 2, "longitude": 2}, {"latitude": 1, "longitude": 1}]
        """;
    for (String body :
        List.of(
            area("Crossed", crossed, null, null),
            area("Line", sameCorner, null, null),
            """
            {"name": "Both", "kind": "RADIUS", "radiusMeters": 10, "boundary": %s}
            """
                .formatted(SQUARE),
            "{\"name\": \"None\", \"kind\": \"AREA\"}")) {
      asManager(post(zones()).content(body))
          .andExpect(status().isBadRequest())
          .andExpect(matchesContract())
          .andExpect(jsonPath("$.code").value("INVALID_DELIVERY_ZONE"));
    }
  }

  @Test
  void create_outOfRangeValues_isValidationFailed() throws Exception {
    asManager(post(zones()).content(radius("Far", 100_001, "-1")))
        .andExpect(status().isBadRequest())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.errors.length()").value(2));
  }

  @Test
  void zones_ofUnknownLocation_areNotFound() throws Exception {
    as("OWNER", get("/api/v1/admin/locations/%s/delivery-zones".formatted(UUID.randomUUID())))
        .andExpect(status().isNotFound());
    asManager(
            put(zone(UUID.randomUUID().toString()))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(radius("Nearby", 1000, null)))
        .andExpect(status().isNotFound());
  }

  @Test
  void managerOfAnotherLocation_isRefusedThisLocationsZones() throws Exception {
    String id = idOf(create(radius("Nearby", 1000, null)));
    UUID elsewhere =
        TestStaff.assignedTo(
            JdbcClient.create(dataSource),
            tenant.getId(),
            TestLocations.insert(JdbcClient.create(dataSource), tenant.getId()));

    for (MockHttpServletRequestBuilder request :
        List.of(
            get(zones()),
            post(zones()).content(radius("Far", 3000, null)),
            put(zone(id))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(radius("Wider", 2000, null)),
            delete(zone(id)))) {
      as("MANAGER", elsewhere, request)
          .andExpect(status().isForbidden())
          .andExpect(matchesContract())
          .andExpect(jsonPath("$.code").value("LOCATION_NOT_ASSIGNED"));
    }
    as("OWNER", get(zones()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].name").value("Nearby"));
  }

  @Test
  void check_insideTwoZones_quotesTheCheaperWithTheLocationMinimum() throws Exception {
    create(area("Midtown", MIDTOWN, "4.00", null));
    create(area("Square", SQUARE, "1.00", "20.00"));

    check(point(LAT, LNG))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.deliverable").value(true))
        .andExpect(jsonPath("$.zone.name").value("Square"))
        .andExpect(jsonPath("$.deliveryFee.amount").value("1.00"))
        .andExpect(jsonPath("$.minOrderAmount.amount").value("20.00"))
        .andExpect(jsonPath("$.reason").doesNotExist());
    check(point(40.750, -73.995))
        .andExpect(jsonPath("$.zone.name").value("Midtown"))
        .andExpect(jsonPath("$.deliveryFee.amount").value("4.00"))
        .andExpect(jsonPath("$.minOrderAmount.amount").value("15.00"));
  }

  @Test
  void check_onTheEdgeOfAnArea_countsAsInside() throws Exception {
    create(area("Square", SQUARE, null, null));
    JdbcClient.create(dataSource)
        .sql("update locations set delivery_min_order_amount = 12.00 where id = ?")
        .param(UUID.fromString(location))
        .update();

    check(point(40.755, -73.985))
        .andExpect(jsonPath("$.deliverable").value(true))
        .andExpect(jsonPath("$.deliveryFee.amount").value("5.00"))
        .andExpect(jsonPath("$.minOrderAmount.amount").value("12.00"));
    check(point(40.7549, -73.985))
        .andExpect(jsonPath("$.deliverable").value(false))
        .andExpect(jsonPath("$.reason").value("OUTSIDE_DELIVERY_ZONES"));
  }

  @Test
  void check_radius_measuresMetresFromTheLocation() throws Exception {
    create(radius("Nearby", 1000, null));

    // 0.0089 degrees north is about 990 m; 0.0091 is about 1012 m.
    check(point(LAT + 0.0089, LNG)).andExpect(jsonPath("$.deliverable").value(true));
    check(point(LAT + 0.0091, LNG)).andExpect(jsonPath("$.deliverable").value(false));
  }

  @Test
  void check_radiusZoneOfLocationNotYetGeocoded_coversNothing() throws Exception {
    create(radius("Nearby", 1000, null));
    JdbcClient.create(dataSource)
        .sql("update locations set point = null where id = ?")
        .param(UUID.fromString(location))
        .update();

    check(point(LAT, LNG)).andExpect(jsonPath("$.deliverable").value(false));
  }

  @Test
  void check_locationWithoutDelivery_saysSo() throws Exception {
    create(area("Square", SQUARE, null, null));
    JdbcClient.create(dataSource)
        .sql("update locations set accepts_delivery = false where id = ?")
        .param(UUID.fromString(location))
        .update();

    check(point(LAT, LNG))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.deliverable").value(false))
        .andExpect(jsonPath("$.reason").value("DELIVERY_NOT_OFFERED"));
  }

  @Test
  void check_address_isGeocodedThenChecked() throws Exception {
    create(area("Square", SQUARE, null, null));
    given(google.lookUp("1 broadway, new york, ny 10004, us")).willReturn(Optional.empty());
    given(google.lookUp("1501 broadway, new york, ny 10036, us"))
        .willReturn(Optional.of(new Coordinates(LAT, LNG)));

    check(address("1501 Broadway", "10036"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.deliverable").value(true));
    check(address("1 Broadway", "10004"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("ADDRESS_NOT_FOUND"));
  }

  @Test
  void check_addressesPastTheDailyBudget_areRefused_whileCheckoutAndOtherRestaurantsGoOn()
      throws Exception {
    create(area("Square", SQUARE, null, null));
    given(google.lookUp(any())).willReturn(Optional.of(new Coordinates(LAT, LNG)));
    for (String street : List.of("1501 Broadway", "1 Times Sq", "2 Times Sq")) {
      check(address(street, "10036")).andExpect(status().isOk());
    }

    // The public check has spent the restaurant's 3 lookups for today (KAN-266).
    check(address("3 Times Sq", "10036"))
        .andExpect(status().isTooManyRequests())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("MAPS_BUDGET_EXHAUSTED"));
    // A stored answer and a point cost nothing and still work.
    check(address("1501 Broadway", "10036")).andExpect(status().isOk());
    check(point(LAT, LNG)).andExpect(status().isOk());
    // Checkout's own address check never spends or waits on the budget.
    try (TenantContext.Scope ignored = TenantContext.open(tenant.getId())) {
      assertThat(
              deliveryZones
                  .quote(
                      UUID.fromString(location),
                      new PostalAddress("4 Times Sq", null, "New York", "NY", "10036", "US"))
                  .deliverable())
          .isTrue();
    }

    // Another restaurant still has its whole budget.
    deliveringRestaurant();
    create(area("Square", SQUARE, null, null));
    check(address("5 Times Sq", "10036")).andExpect(status().isOk());
  }

  @Test
  void cartChecksAndQuotes_pastOneVisitorsDailyLookups_areRefused_whileOtherVisitorsGoOn()
      throws Exception {
    create(area("Square", SQUARE, null, null));
    openAllDay();
    given(google.lookUp(any())).willReturn(Optional.of(new Coordinates(LAT, LNG)));
    // Anyone may ask these two without signing in, so a made-up item is enough to reach the lookup.
    for (int number = 1; number <= 3; number++) {
      delivery("cart-check", "%d Cart St".formatted(number), "")
          .andExpect(jsonPath("$.code").value("ITEM_NOT_ON_MENU"));
      delivery("order-quotes", "%d Quote St".formatted(number), PAYMENT)
          .andExpect(jsonPath("$.code").value("ITEM_NOT_ON_MENU"));
    }

    for (String route : List.of("cart-check", "order-quotes")) {
      delivery(route, "7 New St", "cart-check".equals(route) ? "" : PAYMENT)
          .andExpect(status().isTooManyRequests())
          .andExpect(jsonPath("$.code").value("MAPS_BUDGET_EXHAUSTED"));
    }
    verify(google, times(6)).lookUp(any());
    // An address already looked up stays free, and another visitor has their own budget.
    delivery("cart-check", "1 Cart St", "").andExpect(jsonPath("$.code").value("ITEM_NOT_ON_MENU"));
    visitor = TestData.publicIpv4();
    delivery("cart-check", "7 New St", "").andExpect(jsonPath("$.code").value("ITEM_NOT_ON_MENU"));
  }

  @Test
  void check_bothOrNeitherPlace_isValidationFailed() throws Exception {
    String both =
        """
        {"point": {"latitude": 1, "longitude": 1}, "address": %s}
        """
            .formatted(ADDRESS);
    for (String body : List.of("{}", both)) {
      check(body)
          .andExpect(status().isBadRequest())
          .andExpect(matchesContract())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
    check(point(91, 0)).andExpect(status().isBadRequest());
  }

  @Test
  void check_locationOfAnotherRestaurant_isNotFound() throws Exception {
    create(area("Square", SQUARE, null, null));
    Tenant other = tenants.save(new Tenant("zones-%s".formatted(UUID.randomUUID()), "Other"));

    mvc.perform(
            post("/api/v1/locations/{id}/delivery-check", location)
                .header("X-Tenant", other.getSlug())
                .contentType(MediaType.APPLICATION_JSON)
                .content(point(LAT, LNG))
                .with(csrf()))
        .andExpect(status().isNotFound());
  }

  private ResultActions check(String body) throws Exception {
    return mvc.perform(
        post("/api/v1/locations/{id}/delivery-check", location)
            .header("X-Tenant", tenant.getSlug())
            .contentType(MediaType.APPLICATION_JSON)
            .content(body)
            .with(fromVisitor())
            .with(csrf()));
  }

  private ResultActions delivery(String route, String line1, String more) throws Exception {
    String body =
        """
        {"fulfillment": "DELIVERY", "delivery": %s,
         "lines": [{"itemId": "%s", "quantity": 1}]%s}
        """
            .formatted(address(line1, "10036"), UUID.randomUUID(), more);
    return mvc.perform(
        post("/api/v1/locations/{id}/{route}", location, route)
            .header("X-Tenant", tenant.getSlug())
            .contentType(MediaType.APPLICATION_JSON)
            .content(body)
            .with(fromVisitor())
            .with(csrf()));
  }

  private RequestPostProcessor fromVisitor() {
    return request -> {
      request.setRemoteAddr(visitor);
      return request;
    };
  }

  private void openAllDay() throws Exception {
    String windows =
        Arrays.stream(DayOfWeek.values())
            .map(day ->
                "{\"day\": \"%s\", \"opensAt\": \"00:00:00\", \"closesAt\": \"00:00:00\"}"
                    .formatted(day))
            .collect(Collectors.joining(", "));
    as(
            "OWNER",
            put("/api/v1/admin/locations/%s/hours".formatted(location))
                .header(HttpHeaders.IF_MATCH, "*")
                .content("{\"windows\": [%s]}".formatted(windows)))
        .andExpect(status().isOk());
  }

  private MvcResult create(String body) throws Exception {
    return asManager(post(zones()).content(body)).andExpect(status().isCreated()).andReturn();
  }

  private String zones() {
    return "/api/v1/admin/locations/%s/delivery-zones".formatted(location);
  }

  private String zone(String id) {
    return "%s/%s".formatted(zones(), id);
  }

  private String idOf(MvcResult result) throws Exception {
    return json.readTree(result.getResponse().getContentAsString()).get("id").asString();
  }

  private String createLocation() throws Exception {
    MvcResult result =
        as(
                "OWNER",
                post("/api/v1/admin/locations")
                    .content(
                        """
                        {"slug": "times-square", "name": "Times Square",
                         "address": {"line1": "1501 Broadway", "city": "New York",
                                     "region": "NY", "postalCode": "10036", "countryCode": "US"},
                         "phone": "+12125550123", "timeZone": "America/New_York",
                         "currency": "USD", "orderPrefix": "TS-"}
                        """))
            .andExpect(status().isCreated())
            .andReturn();
    return idOf(result);
  }

  /** A manager who works at the test's location (BR-007). */
  private ResultActions asManager(MockHttpServletRequestBuilder request) throws Exception {
    return as(
        "MANAGER",
        TestStaff.assignedTo(
            JdbcClient.create(dataSource), tenant.getId(), UUID.fromString(location)),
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

  private List<String> auditActions(String zoneId) {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select action from audit_events where target_type = 'delivery_zone'
             and target_id = :id order by created_at, id
            """)
        .param("id", zoneId)
        .query(String.class)
        .list();
  }

  private static String radius(String name, int meters, String fee) {
    return "{\"name\": \"%s\", \"kind\": \"RADIUS\", \"radiusMeters\": %d%s}"
        .formatted(name, meters, optional("deliveryFee", fee));
  }

  private static String area(String name, String boundary, String fee, String minimum) {
    return "{\"name\": \"%s\", \"kind\": \"AREA\", \"boundary\": %s%s%s}"
        .formatted(
            name, boundary, optional("deliveryFee", fee), optional("minOrderAmount", minimum));
  }

  private static String optional(String field, String value) {
    return value == null ? "" : ", \"%s\": \"%s\"".formatted(field, value);
  }

  private static String point(double latitude, double longitude) {
    return "{\"point\": {\"latitude\": %s, \"longitude\": %s}}".formatted(latitude, longitude);
  }

  private static String address(String line1, String postalCode) {
    return "{\"address\": %s}"
        .formatted(ADDRESS.replace("1501 Broadway", line1).replace("10036", postalCode));
  }
}
