package dev.manish.dishpatch.identity.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Customers' saved addresses through the whole filter chain against Postgres (KAN-72). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class AddressIT {

  private static final String ADDRESSES = "/api/v1/me/addresses";
  private static final String HASH =
      "{bcrypt}$2a$12$abcdefghijklmnopqrstuuabcdefghijklmnopqrstuvwxyz01234";

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenants;
  @Autowired private UserRepository users;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private TransactionTemplate transactions;
  @Autowired private JsonMapper json;
  @Autowired private DataSource dataSource;

  private Tenant tenant;
  private UUID ana;
  private UUID ben;

  @BeforeEach
  void setUp() {
    tenant = tenants.save(new Tenant("addr-%s".formatted(UUID.randomUUID()), "Addresses"));
    ana = customer(tenant, "ana");
    ben = customer(tenant, "ben");
  }

  @Test
  void create_firstAddress_isTheDefaultWithItsEtag() throws Exception {
    as(ana, post(ADDRESSES).content(address("Home", false)))
        .andExpect(status().isCreated())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
        .andExpect(header().exists(HttpHeaders.LOCATION))
        .andExpect(jsonPath("$.label").value("Home"))
        .andExpect(jsonPath("$.isDefault").value(true))
        .andExpect(jsonPath("$.latitude").doesNotExist());
  }

  @Test
  void create_newDefault_takesTheMarkOffTheOldOne() throws Exception {
    String home = create(ana, "Home", false);
    String work = create(ana, "Work", true);

    as(ana, get(ADDRESSES))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content.length()").value(2))
        .andExpect(jsonPath("$.content[0].id").value(work))
        .andExpect(jsonPath("$.content[0].isDefault").value(true))
        .andExpect(jsonPath("$.content[1].id").value(home))
        .andExpect(jsonPath("$.content[1].isDefault").value(false));
  }

  @Test
  void create_pastTheLimit_isRefused_untilOneIsRemoved() throws Exception {
    String first = create(ana, "Home", false);
    JdbcClient.create(dataSource)
        .sql(
            """
            insert into customer_addresses
              (id, tenant_id, user_id, label, line1, city, region, postal_code, country_code)
            select gen_random_uuid(), tenant_id, user_id, 'Copy ' || g, line1, city, region,
                   postal_code, country_code
            from customer_addresses, generate_series(2, 50) g where id = ?
            """)
        .param(UUID.fromString(first))
        .update();

    as(ana, post(ADDRESSES).content(address("One too many", false)))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("ADDRESS_LIMIT_REACHED"))
        .andExpect(matchesContract());
    create(ben, "Ben's own", false);

    as(ana, delete("%s/%s".formatted(ADDRESSES, first))).andExpect(status().isNoContent());
    create(ana, "Fits again", false);
  }

  @Test
  void twoFirstAddressesAtOnce_areBothSaved_withOneDefault() throws Exception {
    CyclicBarrier start = new CyclicBarrier(2);
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<Integer>> answers =
          Stream.of("Home", "Work")
              .map(label ->
                  pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return as(ana, post(ADDRESSES).content(address(label, true)))
                        .andReturn()
                        .getResponse()
                        .getStatus();
                  }))
              .toList();
      for (Future<Integer> answer : answers) {
        assertThat(answer.get(30, TimeUnit.SECONDS)).isEqualTo(201);
      }
    }

    assertThat(
            JdbcClient.create(dataSource)
                .sql("select count(*) from customer_addresses where user_id = ? and is_default")
                .param(ana)
                .query(Integer.class)
                .single())
        .isOne();
  }

  @Test
  void update_makeDefaultAndChange_withIfMatch() throws Exception {
    String home = create(ana, "Home", false);
    String work = create(ana, "Work", false);

    as(
            ana,
            put("%s/%s".formatted(ADDRESSES, work))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(address("Office", true)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.label").value("Office"))
        .andExpect(jsonPath("$.isDefault").value(true));
    as(ana, get("%s/%s".formatted(ADDRESSES, home)))
        .andExpect(jsonPath("$.isDefault").value(false));

    as(
            ana,
            put("%s/%s".formatted(ADDRESSES, work))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(address("Old", false)))
        .andExpect(status().isPreconditionFailed())
        .andExpect(matchesContract());
    as(ana, put("%s/%s".formatted(ADDRESSES, work)).content(address("Old", false)))
        .andExpect(status().isPreconditionRequired());
  }

  @Test
  void geocodedDefault_showsItsCoordinatesAndStaysDefaultWhenMarkedAgain() throws Exception {
    String home = create(ana, "Home", true);
    JdbcClient.create(dataSource)
        .sql(
            "update customer_addresses set point = ST_SetSRID(ST_MakePoint(-97.5, 30.25), 4326)"
                + " where id = ?")
        .param(UUID.fromString(home))
        .update();

    as(
            ana,
            put("%s/%s".formatted(ADDRESSES, home))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(address("Home", true)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.isDefault").value(true))
        .andExpect(jsonPath("$.latitude").value("30.25"))
        .andExpect(jsonPath("$.longitude").value("-97.5"));
  }

  @Test
  void delete_removesTheAddress() throws Exception {
    String home = create(ana, "Home", false);

    as(ana, delete("%s/%s".formatted(ADDRESSES, home)))
        .andExpect(status().isNoContent())
        .andExpect(matchesContract());
    as(ana, get("%s/%s".formatted(ADDRESSES, home))).andExpect(status().isNotFound());
  }

  @Test
  void anotherCustomersAddress_isNotFound() throws Exception {
    String home = create(ana, "Home", false);

    as(ben, get("%s/%s".formatted(ADDRESSES, home)))
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
    as(
            ben,
            put("%s/%s".formatted(ADDRESSES, home))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(address("X", false)))
        .andExpect(status().isNotFound());
    as(ben, delete("%s/%s".formatted(ADDRESSES, home))).andExpect(status().isNotFound());
    as(ben, get(ADDRESSES)).andExpect(jsonPath("$.content").isEmpty());
  }

  @Test
  void addressOfAnotherRestaurantsCustomer_isNotFound() throws Exception {
    String home = create(ana, "Home", false);
    Tenant other = tenants.save(new Tenant("addr-%s".formatted(UUID.randomUUID()), "Other"));
    UUID stranger = customer(other, "ana");

    mvc.perform(
            get("%s/%s".formatted(ADDRESSES, home))
                .header("X-Tenant", other.getSlug())
                .header(
                    HttpHeaders.AUTHORIZATION,
                    "Bearer %s".formatted(token(other, stranger, "CUSTOMER"))))
        .andExpect(status().isNotFound());
  }

  @Test
  void create_missingStreet_isValidationFailed() throws Exception {
    as(ana, post(ADDRESSES).content("{\"city\": \"Austin\", \"isDefault\": false}"))
        .andExpect(status().isBadRequest())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void create_forAnAccountThatIsGone_asksToSignInAgain() throws Exception {
    as(UUID.randomUUID(), post(ADDRESSES).content(address("Home", false)))
        .andExpect(status().isUnauthorized())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
  }

  @Test
  void staff_areRefused() throws Exception {
    mvc.perform(
            get(ADDRESSES)
                .header("X-Tenant", tenant.getSlug())
                .header(
                    HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token(tenant, ana, "STAFF"))))
        .andExpect(status().isForbidden());
  }

  private String create(UUID customer, String label, boolean isDefault) throws Exception {
    String body =
        as(customer, post(ADDRESSES).content(address(label, isDefault)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return json.readTree(body).get("id").asString();
  }

  private ResultActions as(UUID customer, MockHttpServletRequestBuilder request) throws Exception {
    return mvc.perform(
        request
            .header("X-Tenant", tenant.getSlug())
            .header(
                HttpHeaders.AUTHORIZATION,
                "Bearer %s".formatted(token(tenant, customer, "CUSTOMER")))
            .contentType(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  private String token(Tenant owner, UUID user, String role) {
    TokenAudience audience = "CUSTOMER".equals(role) ? TokenAudience.CUSTOMER : TokenAudience.STAFF;
    return tokens.issueForTenant(audience, user, owner.getId(), List.of(role), true).value();
  }

  private UUID customer(Tenant owner, String name) {
    return TwoTenants.as(
        owner,
        () ->
            transactions.execute(status ->
                users.save(new User(TestData.email(), HASH, name, Role.CUSTOMER)).getId()));
  }

  private static final String ADDRESS =
      """
      {"label": "%s", "line1": "1 Main St", "line2": "Apt 2", "city": "Austin", "region": "TX",
       "postalCode": "78701", "countryCode": "US", "instructions": "Ring twice",
       "isDefault": %s}
      """;

  private static String address(String label, boolean isDefault) {
    return ADDRESS.formatted(label, isDefault);
  }
}
