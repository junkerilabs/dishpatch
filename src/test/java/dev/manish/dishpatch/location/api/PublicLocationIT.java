package dev.manish.dishpatch.location.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.kagkarlsson.scheduler.Scheduler;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.domain.SpecialHours;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.location.infrastructure.SpecialHoursRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.support.BackgroundTasks;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestPaymentAccounts;
import dev.manish.dishpatch.support.TwoTenants;
import jakarta.persistence.EntityManagerFactory;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The storefront's location reads through the whole filter chain against Postgres (KAN-74). */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class PublicLocationIT {

  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

  @Autowired private MockMvc mvc;
  @Autowired private DataSource dataSource;
  @Autowired private TenantRepository tenants;
  @Autowired private LocationRepository locations;
  @Autowired private SpecialHoursRepository specialHours;
  @Autowired private TransactionTemplate transaction;
  @Autowired private CacheManager caches;
  @Autowired private EntityManagerFactory entityManagerFactory;
  @Autowired private Scheduler scheduler;
  @Autowired private JsonMapper json;

  private Tenant tenant;

  @BeforeEach
  void setUp() {
    tenant = tenants.save(new Tenant("pub-%s".formatted(UUID.randomUUID()), "Public locations"));
    caches.getCacheNames().forEach(name -> caches.getCache(name).clear());
  }

  @Test
  void list_anonymous_returnsTheLocationsByNameWithOnlyPublicFields() throws Exception {
    UUID uptown = save("uptown", "Uptown", true);
    UUID downtown = save("downtown", "Downtown", false);

    MvcResult result =
        mvc.perform(get("/api/v1/locations").header("X-Tenant", tenant.getSlug()))
            .andExpect(status().isOk())
            .andExpect(header().stringValues(HttpHeaders.VARY, hasItem("X-Tenant")))
            .andExpect(matchesContract())
            .andExpect(jsonPath("$.content[0].id").value(downtown.toString()))
            .andExpect(jsonPath("$.content[0].openNow").value(false))
            .andExpect(jsonPath("$.content[0].nextOpening").doesNotExist())
            .andExpect(jsonPath("$.content[1].id").value(uptown.toString()))
            .andExpect(jsonPath("$.content[1].openNow").value(true))
            .andExpect(jsonPath("$.page.totalElements").value(2))
            .andReturn();

    JsonNode first = json.readTree(result.getResponse().getContentAsString()).get("content").get(1);
    assertThat(first.propertyNames())
        .containsExactlyInAnyOrder(
            "id",
            "slug",
            "name",
            "address",
            "phone",
            "timeZone",
            "acceptsPickup",
            "acceptsDelivery",
            "openNow",
            "paused");
  }

  @Test
  void list_sortOnAnUnlistedProperty_isBadRequest() throws Exception {
    mvc.perform(
            get("/api/v1/locations").param("sort", "taxRate").header("X-Tenant", tenant.getSlug()))
        .andExpect(status().isBadRequest())
        .andExpect(matchesContract());
  }

  @Test
  void list_moreLocations_runsTheSameNumberOfQueries() throws Exception {
    save("first", "First", true);
    final long one = queriesFor("/api/v1/locations");
    save("second", "Second", true);
    save("third", "Third", true);
    caches.getCacheNames().forEach(name -> caches.getCache(name).clear());

    assertThat(queriesFor("/api/v1/locations")).isEqualTo(one).isLessThanOrEqualTo(4);
  }

  @Test
  void get_returnsHoursAmountsOptionsAndUpcomingSpecialHours() throws Exception {
    UUID id = save("main", "Main", true);
    LocalDate today = LocalDate.now(NEW_YORK);
    inTenant(() -> {
      specialHours.save(SpecialHours.closed(id, today.minusDays(1), "Past"));
      return specialHours.save(SpecialHours.closed(id, today.plusDays(3), "Holiday"));
    });
    TestPaymentAccounts.connect(JdbcClient.create(dataSource), tenant.getId(), id);

    mvc.perform(get("/api/v1/locations/{id}", id).header("X-Tenant", tenant.getSlug()))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "max-age=60, public"))
        .andExpect(header().stringValues(HttpHeaders.VARY, hasItem("X-Tenant")))
        .andExpect(header().exists(HttpHeaders.ETAG))
        .andExpect(jsonPath("$.timeZone").value("America/New_York"))
        .andExpect(jsonPath("$.currency").value("USD"))
        .andExpect(jsonPath("$.minOrderAmount.amount").value("0.00"))
        .andExpect(jsonPath("$.taxRate").value("0.00000"))
        .andExpect(jsonPath("$.paymentMethods.online").value(true))
        .andExpect(jsonPath("$.cardPayment.publishableKey").value("pk_test_stub"))
        .andExpect(jsonPath("$.tips.percentages[0]").value(10))
        .andExpect(jsonPath("$.weeklyHours.length()").value(7))
        .andExpect(jsonPath("$.weeklyHours[0].day").value("MONDAY"))
        .andExpect(jsonPath("$.weeklyHours[0].opensAt").value("00:00:00"))
        .andExpect(jsonPath("$.specialHours.length()").value(1))
        .andExpect(jsonPath("$.specialHours[0].note").value("Holiday"))
        .andExpect(jsonPath("$.specialHours[0].opensAt").doesNotExist());
  }

  @Test
  void get_withTheSameEtag_isNotModified() throws Exception {
    UUID id = save("main", "Main", true);
    String etag =
        mvc.perform(get("/api/v1/locations/{id}", id).header("X-Tenant", tenant.getSlug()))
            .andReturn()
            .getResponse()
            .getHeader(HttpHeaders.ETAG);

    mvc.perform(
            get("/api/v1/locations/{id}", id)
                .header("X-Tenant", tenant.getSlug())
                .header(HttpHeaders.IF_NONE_MATCH, etag))
        .andExpect(status().isNotModified())
        .andExpect(matchesContract())
        .andExpect(content().string(""));
  }

  @Test
  void get_secondRead_isServedFromTheCache() throws Exception {
    UUID id = save("main", "Main", true);
    long first = queriesFor("/api/v1/locations/%s".formatted(id));

    // What is left is resolving the tenant from the X-Tenant header, which every request does, and
    // whether Stripe lets the location take cards, which must never be out of date.
    assertThat(queriesFor("/api/v1/locations/%s".formatted(id)))
        .isLessThan(first)
        .isLessThanOrEqualTo(2);
  }

  @Test
  void get_unknownOrArchivedLocation_isNotFound() throws Exception {
    UUID id = save("main", "Main", true);
    inTenant(() -> {
      locations.delete(locations.findById(id).orElseThrow());
      return null;
    });

    for (UUID missing : List.of(id, UUID.randomUUID())) {
      mvc.perform(get("/api/v1/locations/{id}", missing).header("X-Tenant", tenant.getSlug()))
          .andExpect(status().isNotFound())
          .andExpect(matchesContract())
          .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }
  }

  @Test
  void get_otherResponsesStillForbidCaching() throws Exception {
    mvc.perform(get("/api/v1/auth/csrf").header("X-Tenant", tenant.getSlug()))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().doesNotExist(HttpHeaders.ETAG));
  }

  private long queriesFor(String path) throws Exception {
    Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    return BackgroundTasks.whilePaused(
        scheduler,
        () -> {
          statistics.clear();
          mvc.perform(get(path).header("X-Tenant", tenant.getSlug())).andExpect(status().isOk());
          return statistics.getPrepareStatementCount();
        });
  }

  private UUID save(String slug, String name, boolean openAllWeek) {
    return inTenant(() -> {
      Location location =
          new Location(
              slug,
              name,
              new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
              "+12125550123",
              NEW_YORK,
              Currency.getInstance("USD"),
              "M-");
      if (openAllWeek) {
        location.replaceWeeklyHours(
            Arrays.stream(DayOfWeek.values())
                .map(day -> new OpeningWindow(day, LocalTime.MIDNIGHT, LocalTime.MIDNIGHT))
                .toList());
      }
      return locations.save(location).getId();
    });
  }

  private <T> T inTenant(Supplier<T> work) {
    return TwoTenants.as(tenant, () -> transaction.execute(status -> work.get()));
  }
}
