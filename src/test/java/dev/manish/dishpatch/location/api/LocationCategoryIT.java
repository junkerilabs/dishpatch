package dev.manish.dishpatch.location.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.location.application.LocationCategoryAssignments;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TwoTenants;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Operators keep location categories and assign them to a tenant's locations (KAN-160). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class LocationCategoryIT {

  private static final String CATEGORIES = PlatformLocationCategoryController.PATH;

  private static final String NEW_LOCATION =
      """
      {"slug": "main", "name": "Main Street",
       "address": {"line1": "1 Main St", "city": "New York", "region": "NY",
                   "postalCode": "10001", "countryCode": "US"},
       "phone": "+12125550123", "timeZone": "America/New_York", "currency": "USD",
       "orderPrefix": "MS-"}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;
  @Autowired private LocationCategoryAssignments assignments;

  private String operatorToken;
  private String marker;

  @BeforeEach
  void setUp() {
    operatorToken = tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR")).value();
    marker = UUID.randomUUID().toString().substring(0, 8);
  }

  @Test
  void createRenameAndArchive_showInThePublicListAtOnce() throws Exception {
    Tenant tenant = tenant();
    JsonNode created =
        read(
            asOperator(post(CATEGORIES).content(name(" Pizza " + marker + " ")))
                .andExpect(status().isCreated())
                .andExpect(matchesContract())
                .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
                .andExpect(jsonPath("$.name").value("Pizza " + marker)));
    String id = created.get("id").asString();
    publicList(tenant)
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "max-age=300, public"));
    assertThat(publicNames(tenant)).contains("Pizza " + marker);

    asOperator(post(CATEGORIES).content(name("PIZZA " + marker)))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("LOCATION_CATEGORY_NAME_TAKEN"));
    asOperator(put(CATEGORIES + "/" + id).content(name("Pizzeria " + marker)))
        .andExpect(status().isPreconditionRequired());
    asOperator(
            put(CATEGORIES + "/" + id)
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(name("Pizzeria " + marker)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""));
    assertThat(publicNames(tenant)).contains("Pizzeria " + marker);

    asOperator(post(CATEGORIES + "/" + id + "/archive").header(HttpHeaders.IF_MATCH, "\"1\""))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.archivedAt").isNotEmpty());
    assertThat(publicNames(tenant)).doesNotContain("Pizzeria " + marker);
    asOperator(get(CATEGORIES))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$[?(@.id == '" + id + "')].archivedAt").isNotEmpty());
    assertThat(platformActions(id))
        .containsExactly(
            "LOCATION_CATEGORY_CREATED", "LOCATION_CATEGORY_RENAMED", "LOCATION_CATEGORY_ARCHIVED");
  }

  @Test
  void reorder_needsEveryCategoryInUseOnce() throws Exception {
    create("Burgers " + marker);
    create("Sushi " + marker);
    List<String> inUse = new ArrayList<>();
    for (JsonNode category : read(asOperator(get(CATEGORIES)))) {
      if (!category.has("archivedAt") || category.get("archivedAt").isNull()) {
        inUse.add(category.get("id").asString());
      }
    }
    Collections.reverse(inUse);

    asOperator(put(CATEGORIES + "/order").content(order(inUse.subList(1, inUse.size()))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("LOCATION_CATEGORY_ORDER_INVALID"));
    List<String> duplicated = new ArrayList<>(inUse);
    duplicated.set(1, duplicated.get(0));
    asOperator(put(CATEGORIES + "/order").content(order(duplicated)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("LOCATION_CATEGORY_ORDER_INVALID"));
    asOperator(put(CATEGORIES + "/order").content(order(inUse)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$[0].id").value(inUse.get(0)))
        .andExpect(jsonPath("$[0].position").value(0));
  }

  @Test
  void assign_keepsArchivedOnesButRefusesNewArchivedOrUnknownOnes() throws Exception {
    Tenant tenant = tenant();
    String location = location(tenant);
    String pizza = create("Pizza " + marker);
    String vegan = create("Vegan " + marker);
    String closed = create("Closed " + marker);
    asOperator(post(CATEGORIES + "/" + closed + "/archive").header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isOk());
    String categories =
        "/api/v1/platform/tenants/" + tenant.getId() + "/locations/" + location + "/categories";

    asOperator(put(categories).content(ids(pizza, vegan)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.length()").value(2));
    asOperator(post(CATEGORIES + "/" + vegan + "/archive").header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isOk());
    asOperator(put(categories).content(ids(vegan)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].id").value(vegan));
    asOperator(put(categories).content(ids(vegan, closed)))
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOCATION_CATEGORIES_INVALID"));
    asOperator(put(categories).content(ids(pizza, UUID.randomUUID().toString())))
        .andExpect(status().isUnprocessableContent());
    asOperator(get(categories))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].id").value(vegan));
    asOperator(
            get(
                "/api/v1/platform/tenants/"
                    + tenant().getId()
                    + "/locations/"
                    + location
                    + "/categories"))
        .andExpect(status().isNotFound());
    assertThat(
            JdbcClient.create(dataSource)
                .sql(
                    "select actor_type || ':' || action from audit_events where tenant_id = ?"
                        + " and action = 'LOCATION_CATEGORIES_CHANGED'")
                .param(tenant.getId())
                .query(String.class)
                .list())
        .containsExactly(
            "OPERATOR:LOCATION_CATEGORIES_CHANGED", "OPERATOR:LOCATION_CATEGORIES_CHANGED");
  }

  @Test
  void assign_moreThanTen_isValidationFailed() throws Exception {
    Tenant tenant = tenant();
    String location = location(tenant);
    String[] many = new String[11];
    for (int i = 0; i < many.length; i++) {
      many[i] = UUID.randomUUID().toString();
    }

    asOperator(
            put("/api/v1/platform/tenants/"
                    + tenant.getId()
                    + "/locations/"
                    + location
                    + "/categories")
                .content(ids(many)))
        .andExpect(status().isBadRequest());
  }

  @Test
  void assign_moreThanTenThroughTheService_isRefused() throws Exception {
    Tenant tenant = tenant();
    UUID location = UUID.fromString(location(tenant));
    Set<UUID> many = new HashSet<>();
    while (many.size() < 11) {
      many.add(UUID.randomUUID());
    }

    assertThatThrownBy(() -> TwoTenants.as(tenant, () -> assignments.assign(location, many)))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(LocationErrorCode.LOCATION_CATEGORIES_INVALID));
  }

  @Test
  void create_pastTheLimit_isConflict() throws Exception {
    JdbcClient jdbc = JdbcClient.create(dataSource);
    long existing = jdbc.sql("select count(*) from location_categories").query(Long.class).single();
    for (long i = existing; i < 200; i++) {
      jdbc.sql("insert into location_categories (id, name) values (gen_random_uuid(), ?)")
          .param("Filler " + marker + " " + i)
          .update();
    }
    try {
      asOperator(post(CATEGORIES).content(name("One too many " + marker)))
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.code").value("LOCATION_CATEGORY_LIMIT_REACHED"));
    } finally {
      jdbc.sql("delete from location_categories where name like ?")
          .param("Filler " + marker + " %")
          .update();
    }
  }

  @Test
  void unknownCategory_isNotFound() throws Exception {
    asOperator(
            put(CATEGORIES + "/" + UUID.randomUUID())
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(name("Nothing " + marker)))
        .andExpect(status().isNotFound());
  }

  private Tenant tenant() {
    return tenantRepository.save(new Tenant("lc-" + UUID.randomUUID(), "Categories"));
  }

  private String location(Tenant tenant) throws Exception {
    return read(asOperator(
                post("/api/v1/platform/tenants/" + tenant.getId() + "/locations")
                    .content(NEW_LOCATION))
            .andExpect(status().isCreated()))
        .get("id")
        .asString();
  }

  private String create(String name) throws Exception {
    return read(asOperator(post(CATEGORIES).content(name(name))).andExpect(status().isCreated()))
        .get("id")
        .asString();
  }

  private ResultActions publicList(Tenant tenant) throws Exception {
    return mvc.perform(get("/api/v1/location-categories").header("X-Tenant", tenant.getSlug()));
  }

  private List<String> publicNames(Tenant tenant) throws Exception {
    List<String> names = new ArrayList<>();
    read(publicList(tenant)).forEach(category -> names.add(category.get("name").asString()));
    return names;
  }

  private JsonNode read(ResultActions response) throws Exception {
    return json.readTree(response.andReturn().getResponse().getContentAsString());
  }

  private ResultActions asOperator(MockHttpServletRequestBuilder request) throws Exception {
    return mvc.perform(
        request
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + operatorToken)
            .contentType(MediaType.APPLICATION_JSON));
  }

  private List<String> platformActions(String categoryId) {
    return JdbcClient.create(dataSource)
        .sql(
            "select action from platform_audit_events where target_type = 'location_category'"
                + " and target_id = ? order by created_at")
        .param(categoryId)
        .query(String.class)
        .list();
  }

  private static String name(String name) {
    return "{\"name\": \"" + name + "\"}";
  }

  private static String order(List<String> ids) {
    return "{\"categoryIds\": [\"" + String.join("\", \"", ids) + "\"]}";
  }

  private static String ids(String... ids) {
    return "{\"categoryIds\": [\"" + String.join("\", \"", ids) + "\"]}";
  }
}
