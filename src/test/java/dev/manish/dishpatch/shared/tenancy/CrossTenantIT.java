package dev.manish.dishpatch.shared.tenancy;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.platform.api.TenantFilter;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;

/**
 * Proves that one tenant cannot read another tenant's resources over the API: both tenants get the
 * same data, and asking for the owner's id as the other tenant answers 404 (ADR 0012), exactly as
 * for an id that does not exist.
 *
 * <p>Every module adds a {@link CrossTenantCase} to {@link #cases()} for each endpoint that reads a
 * tenant-owned resource by id. The probe cases below cover the two ways data is read: JPA through
 * Hibernate's tenant filter and raw SQL through {@link TenantJdbc}. MockMvc runs with the tenant
 * filter only, so sign-in rules do not hide the answers. Requests run outside a test transaction,
 * as real ones do, and the tenants are removed afterwards. Endpoints that change or act on a
 * location are listed in {@link #writes()}, where the other tenant's request must answer 404.
 */
@SpringBootTest
@Import({PostgresContainerConfiguration.class, CrossTenantIT.ProbeController.class})
class CrossTenantIT {

  @Autowired private WebApplicationContext context;
  @Autowired private FilterRegistrationBean<TenantFilter> tenantFilter;
  private static final List<String> OWNER = List.of("OWNER");

  @Autowired private TenantRepository tenantRepository;
  @Autowired private TenancyProbeRepository probes;
  @Autowired private LocationRepository locations;
  @Autowired private UserRepository users;
  @Autowired private TransactionTemplate transaction;
  @Autowired private SchemaOwner schemaOwner;

  private MockMvc mvc;
  private TwoTenants tenants;

  /**
   * One endpoint that reads a tenant-owned resource by id.
   *
   * @param name what the endpoint reads, shown in the test name
   * @param seed creates the resource for the bound tenant and returns its id
   * @param path the endpoint's path as a URI template with one {@code {id}} variable
   */
  record CrossTenantCase(String name, Function<CrossTenantIT, UUID> seed, String path) {

    @Override
    public String toString() {
      return name;
    }
  }

  static Stream<CrossTenantCase> cases() {
    return Stream.of(
        new CrossTenantCase("probe read with JPA", CrossTenantIT::seedProbe, "/api/v1/probes/{id}"),
        new CrossTenantCase(
            "probe read with raw SQL", CrossTenantIT::seedProbe, "/api/v1/probes/{id}/name"),
        new CrossTenantCase(
            "public location read", CrossTenantIT::seedLocation, "/api/v1/locations/{id}"),
        new CrossTenantCase(
            "public announcements of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/locations/{id}/announcements"),
        new CrossTenantCase(
            "staff location read", CrossTenantIT::seedLocation, "/api/v1/admin/locations/{id}"),
        new CrossTenantCase(
            "staff announcements of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/admin/locations/{id}/announcements"),
        new CrossTenantCase(
            "staff delivery zones of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/admin/locations/{id}/delivery-zones"),
        new CrossTenantCase(
            "reservation settings of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/admin/locations/{id}/reservation-settings"),
        new CrossTenantCase(
            "reservation options of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/locations/{id}/reservation-options"),
        new CrossTenantCase(
            "reservations of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/locations/{id}/reservations?date=2099-01-01"),
        new CrossTenantCase(
            "contact messages of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/locations/{id}/contact-messages"),
        new CrossTenantCase(
            "catering inquiries of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/locations/{id}/catering-inquiries"),
        new CrossTenantCase(
            "blocked reservation times of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/admin/locations/{id}/reservation-blocks"),
        new CrossTenantCase(
            "staff maps settings of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/admin/locations/{id}/maps-config"),
        new CrossTenantCase(
            "public reviews of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/locations/{id}/reviews"),
        new CrossTenantCase(
            "payment account of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/admin/locations/{id}/payments/account"),
        new CrossTenantCase(
            "disputes of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/locations/{id}/disputes"),
        new CrossTenantCase(
            "integrations of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/admin/locations/{id}/integrations"),
        new CrossTenantCase(
            "fee setting of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/locations/{id}/fees"),
        new CrossTenantCase(
            "paired devices of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/admin/locations/{id}/devices"),
        new CrossTenantCase(
            "device limit of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/admin/locations/{id}/device-limit"),
        new CrossTenantCase(
            "what staff sell at a location",
            CrossTenantIT::seedLocation,
            "/api/v1/locations/{id}/staff-menu"),
        new CrossTenantCase(
            "a kitchen's tickets",
            CrossTenantIT::seedLocation,
            "/api/v1/locations/{id}/kitchen-tickets"),
        new CrossTenantCase(
            "what a kitchen bumped",
            CrossTenantIT::seedLocation,
            "/api/v1/locations/{id}/kitchen-tickets/bumped"),
        new CrossTenantCase(
            "drawer sessions of a location",
            CrossTenantIT::seedLocation,
            "/api/v1/locations/{id}/drawer-sessions"),
        new CrossTenantCase(
            "a kitchen's stations",
            CrossTenantIT::seedLocation,
            "/api/v1/locations/{id}/kitchen-setup"),
        new CrossTenantCase(
            "a location's tables",
            CrossTenantIT::seedLocation,
            "/api/v1/locations/{id}/dining-setup"),
        new CrossTenantCase(
            "who sits at a location's tables",
            CrossTenantIT::seedLocation,
            "/api/v1/locations/{id}/table-sittings"),
        new CrossTenantCase(
            "staff user read", CrossTenantIT::seedUser, "/api/v1/admin/users/{id}"));
  }

  /**
   * One endpoint that changes or acts on a tenant's location. The other tenant's request must
   * answer 404 before it reaches the location or any outside provider, as for a location that does
   * not exist; each endpoint's own tests cover the owner's successful request.
   *
   * @param name what the endpoint does, shown in the test name
   * @param method the HTTP method
   * @param path the endpoint's path as a URI template with one {@code {id}} variable, the location
   * @param body a JSON body that passes validation, or {@code null} for none
   */
  record CrossTenantWrite(String name, HttpMethod method, String path, String body) {

    @Override
    public String toString() {
      return name;
    }
  }

  static Stream<CrossTenantWrite> writes() {
    return Stream.of(
        new CrossTenantWrite(
            "disconnect an integration",
            HttpMethod.DELETE,
            "/api/v1/admin/locations/{id}/integrations/DOORDASH",
            null),
        new CrossTenantWrite(
            "test an integration",
            HttpMethod.POST,
            "/api/v1/admin/locations/{id}/integrations/DOORDASH/test",
            null),
        new CrossTenantWrite(
            "geocode a location", HttpMethod.POST, "/api/v1/admin/locations/{id}/geocode", null),
        new CrossTenantWrite(
            "add a delivery zone",
            HttpMethod.POST,
            "/api/v1/admin/locations/{id}/delivery-zones",
            """
            {"name": "Nearby", "kind": "RADIUS", "radiusMeters": 1000, "deliveryFee": "2.50",
             "minOrderAmount": "15.00"}
            """),
        new CrossTenantWrite(
            "pair a device",
            HttpMethod.POST,
            "/api/v1/admin/locations/{id}/devices",
            """
            {"name": "Front counter", "kind": "TILL"}
            """),
        new CrossTenantWrite(
            "make a code that pairs a device",
            HttpMethod.POST,
            "/api/v1/admin/locations/{id}/device-pairing-codes",
            """
            {"name": "Front counter", "kind": "TILL"}
            """),
        new CrossTenantWrite(
            "unlock PIN entry on a device",
            HttpMethod.DELETE,
            "/api/v1/admin/locations/{id}/devices/" + UUID.randomUUID() + "/pin-lock",
            null),
        new CrossTenantWrite(
            "choose a printer's stations",
            HttpMethod.PUT,
            "/api/v1/locations/{id}/printers/" + UUID.randomUUID() + "/stations",
            """
            {"stationIds": []}
            """),
        new CrossTenantWrite(
            "bump a kitchen ticket",
            HttpMethod.POST,
            "/api/v1/locations/{id}/kitchen-tickets/" + UUID.randomUUID() + "/bump",
            null),
        new CrossTenantWrite(
            "recall a kitchen ticket",
            HttpMethod.POST,
            "/api/v1/locations/{id}/kitchen-tickets/" + UUID.randomUUID() + "/recall",
            null),
        new CrossTenantWrite(
            "put a kitchen ticket first",
            HttpMethod.PUT,
            "/api/v1/locations/{id}/kitchen-tickets/" + UUID.randomUUID() + "/priority",
            """
            {"priority": true}
            """),
        new CrossTenantWrite(
            "print a kitchen ticket",
            HttpMethod.POST,
            "/api/v1/locations/{id}/kitchen-tickets/" + UUID.randomUUID() + "/print",
            null),
        new CrossTenantWrite(
            "mark a line done",
            HttpMethod.PUT,
            "/api/v1/locations/{id}/kitchen-tickets/%s/lines/%s/done"
                .formatted(UUID.randomUUID(), UUID.randomUUID()),
            """
            {"done": true}
            """),
        new CrossTenantWrite(
            "mark an item sold out",
            HttpMethod.PUT,
            "/api/v1/locations/{id}/menu-items/" + UUID.randomUUID() + "/sold-out",
            """
            {"soldOut": true}
            """),
        new CrossTenantWrite(
            "mark a choice sold out",
            HttpMethod.PUT,
            "/api/v1/locations/{id}/modifier-choices/" + UUID.randomUUID() + "/sold-out",
            """
            {"soldOut": true}
            """),
        new CrossTenantWrite(
            "price an order for a guest",
            HttpMethod.POST,
            "/api/v1/locations/{id}/staff-order-quotes",
            """
            {"fulfillment": "PICKUP", "lines": [{"itemId": "%s", "quantity": 1}]}
            """
                .formatted(UUID.randomUUID())),
        new CrossTenantWrite(
            "write to a location",
            HttpMethod.POST,
            "/api/v1/locations/{id}/contact-messages",
            """
            {"name": "Ana", "email": "%s", "subject": "QUESTION", "message": "Is there parking?"}
            """
                .formatted(TestData.email())),
        new CrossTenantWrite(
            "send a catering inquiry",
            HttpMethod.POST,
            "/api/v1/locations/{id}/catering-inquiries",
            """
            {"name": "Ana", "email": "%s", "phone": "+12175550123", "time": "%s", "guests": 80,
             "handover": "PICKUP", "message": "Lunch for a team."}
            """
                .formatted(TestData.email(), LocalDate.now(ZoneOffset.UTC).atTime(12, 0))),
        new CrossTenantWrite(
            "add a phone reservation",
            HttpMethod.POST,
            "/api/v1/locations/{id}/phone-reservations",
            """
            {"time": "%s", "partySize": 2, "name": "Ana", "phone": "+12175550123"}
            """
                .formatted(LocalDate.now(ZoneOffset.UTC).plusDays(7).atTime(18, 0))),
        new CrossTenantWrite(
            "block a reservation time",
            HttpMethod.POST,
            "/api/v1/admin/locations/{id}/reservation-blocks",
            """
            {"from": "2099-01-01T00:00:00", "to": "2099-01-02T00:00:00"}
            """),
        new CrossTenantWrite(
            "check a delivery address",
            HttpMethod.POST,
            "/api/v1/locations/{id}/delivery-check",
            """
            {"point": {"latitude": 40.758, "longitude": -73.9855}}
            """),
        new CrossTenantWrite(
            "start an image upload",
            HttpMethod.POST,
            "/api/v1/admin/locations/{id}/image-uploads",
            """
            {"contentType": "image/jpeg", "bytes": 1000}
            """),
        new CrossTenantWrite(
            "attach an uploaded image",
            HttpMethod.PUT,
            "/api/v1/admin/locations/{id}/image",
            """
            {"publicId": "dishpatch/cross-tenant/locations/missing"}
            """),
        new CrossTenantWrite(
            "remove the image", HttpMethod.DELETE, "/api/v1/admin/locations/{id}/image", null),
        new CrossTenantWrite(
            "start payment onboarding",
            HttpMethod.POST,
            "/api/v1/admin/locations/{id}/payments/onboarding",
            null),
        new CrossTenantWrite(
            "connect an existing Stripe account",
            HttpMethod.POST,
            "/api/v1/admin/locations/{id}/payments/connect-existing",
            null),
        new CrossTenantWrite(
            "add a review",
            HttpMethod.POST,
            "/api/v1/locations/{id}/reviews",
            """
            {"reviewerName": "Ana", "rating": 5, "body": "Great momo.",
             "reviewedAt": "2026-11-01T12:00:00Z", "source": "GOOGLE"}
            """));
  }

  /** Reads probes the two ways module code reads tenant-owned data. */
  @RestController
  static class ProbeController {

    private final TenancyProbeRepository probes;
    private final TenantJdbc tenantJdbc;
    private final TransactionTemplate transaction;

    ProbeController(
        TenancyProbeRepository probes, TenantJdbc tenantJdbc, TransactionTemplate transaction) {
      this.probes = probes;
      this.tenantJdbc = tenantJdbc;
      this.transaction = transaction;
    }

    @GetMapping("/api/v1/probes/{id}")
    String byJpa(@PathVariable UUID id) {
      return transaction
          .execute(status -> probes.findById(id))
          .map(TenancyProbe::getName)
          .orElseThrow(CrossTenantIT::notFound);
    }

    @GetMapping("/api/v1/probes/{id}/name")
    String byRawSql(@PathVariable UUID id) {
      return tenantJdbc
          .sql("select name from tenancy_probes where tenant_id = :tenantId and id = :id")
          .param("id", id)
          .query(String.class)
          .optional()
          .orElseThrow(CrossTenantIT::notFound);
    }
  }

  @BeforeEach
  void setUp() {
    mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(tenantFilter.getFilter()).build();
    tenants = TwoTenants.create(tenantRepository, "cross-tenant");
  }

  @AfterEach
  void removeTenants() {
    // Deleting a tenant cascades to its probes; locations and users are never cascaded, so they go
    // first.
    List<UUID> ids = List.of(tenants.owner().getId(), tenants.other().getId());
    schemaOwner
        .jdbc()
        .sql("delete from locations where tenant_id in (:ids)")
        .param("ids", ids)
        .update();
    schemaOwner
        .jdbc()
        .sql("delete from users where tenant_id in (:ids)")
        .param("ids", ids)
        .update();
    schemaOwner.jdbc().sql("delete from tenants where id in (:ids)").param("ids", ids).update();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cases")
  void otherTenantsId_isNotFound_whileTheOwnerReadsIt(CrossTenantCase endpoint) throws Exception {
    // Each restaurant's own signed-in owner, for the staff endpoints; method security still runs
    // without the filters.
    UUID[] owners = tenants.seedBoth(this::seedOwner);
    UUID[] ids = tenants.seedBoth(() -> endpoint.seed().apply(this));
    UUID ownersId = ids[0];

    asOwner(
            owners[0],
            get(endpoint.path(), ownersId).header(TenantFilter.HEADER, tenants.owner().getSlug()))
        .andExpect(status().isOk());
    asOwner(
            owners[1],
            get(endpoint.path(), ownersId).header(TenantFilter.HEADER, tenants.other().getSlug()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    asOwner(
            owners[1],
            get(endpoint.path(), UUID.randomUUID())
                .header(TenantFilter.HEADER, tenants.other().getSlug()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("writes")
  void otherTenantsLocation_isNotFound_forChanges(CrossTenantWrite endpoint) throws Exception {
    UUID[] owners = tenants.seedBoth(this::seedOwner);
    UUID ownersLocation = tenants.seedBoth(this::seedLocation)[0];

    for (UUID locationId : List.of(ownersLocation, UUID.randomUUID())) {
      MockHttpServletRequestBuilder change =
          request(endpoint.method(), endpoint.path(), locationId)
              .header(TenantFilter.HEADER, tenants.other().getSlug());
      if (endpoint.body() != null) {
        change.contentType(MediaType.APPLICATION_JSON).content(endpoint.body());
      }
      asOwner(owners[1], change)
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }
  }

  /** Signs the owner in for one request; the test has no filter chain to read a bearer token. */
  private ResultActions asOwner(UUID ownerId, RequestBuilder request) throws Exception {
    Jwt accessToken =
        Jwt.withTokenValue(TestData.hex(32))
            .header("alg", "none")
            .subject(ownerId.toString())
            .claim(AccessTokenIssuer.ROLES_CLAIM, OWNER)
            .build();
    SecurityContextHolder.getContext()
        .setAuthentication(
            new JwtAuthenticationToken(
                accessToken, List.of(new SimpleGrantedAuthority("ROLE_OWNER"))));
    try {
      return mvc.perform(request);
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  private UUID seedOwner() {
    return transaction.execute(status ->
        users
            .save(new User(TestData.email(), "not-a-real-hash", TestData.fullName(), Role.OWNER))
            .getId());
  }

  private UUID seedProbe() {
    return transaction.execute(status -> probes.save(new TenancyProbe("same name")).getId());
  }

  private UUID seedLocation() {
    return transaction.execute(status ->
        locations
            .save(
                new Location(
                    "main",
                    "Main",
                    new PostalAddress("1 Main St", null, "Austin", "TX", "78701", "US"),
                    "+15125550123",
                    ZoneId.of("America/Chicago"),
                    Currency.getInstance("USD"),
                    "M-"))
            .getId());
  }

  private UUID seedUser() {
    return transaction.execute(status ->
        users
            .save(new User(TestData.email(), "not-a-real-hash", TestData.fullName(), Role.STAFF))
            .getId());
  }

  private static DomainException notFound() {
    return new DomainException(PlatformErrorCode.NOT_FOUND, "No such probe.");
  }
}
