package dev.manish.dishpatch.location.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.location.application.Announcements;
import dev.manish.dishpatch.location.domain.Announcement;
import dev.manish.dishpatch.location.domain.AnnouncementDisplay;
import dev.manish.dishpatch.location.domain.AnnouncementType;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/** Location announcements through the whole filter chain against Postgres (KAN-78). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class AnnouncementIT {

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenants;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;
  @Autowired private Announcements announcements;

  private Tenant tenant;
  private String location;

  @BeforeEach
  void setUp() throws Exception {
    tenant = tenants.save(new Tenant("news-%s".formatted(UUID.randomUUID()), "News"));
    location = createLocation();
  }

  @Test
  void create_storesTheTextAsGivenAndAuditsIt() throws Exception {
    String body = "Closed <b>Monday</b>\nBack Tuesday & open late";
    MvcResult result =
        asManager(post(admin()).content(announcement("Holiday", body, 5, null, null)))
            .andExpect(status().isCreated())
            .andExpect(matchesContract())
            .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
            .andExpect(jsonPath("$.title").value("Holiday"))
            .andExpect(jsonPath("$.body").value(body))
            .andExpect(jsonPath("$.priority").value(5))
            .andExpect(jsonPath("$.published").value(true))
            .andExpect(jsonPath("$.startsAt").doesNotExist())
            .andReturn();
    String id = idOf(result);

    assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION))
        .endsWith("%s/%s".formatted(admin(), id));
    assertThat(auditActions(id)).containsExactly("ANNOUNCEMENT_CREATED");
  }

  @Test
  void storefront_showsOnlyCurrentPublishedOnesHighestPriorityFirst() throws Exception {
    Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    create(announcement("Low", null, 1, null, null));
    create(announcement("High", null, 9, now.minusSeconds(60), now.plusSeconds(3600)));
    create(announcement("Later", null, 9, now.plusSeconds(3600), null));
    create(announcement("Over", null, 9, now.minusSeconds(7200), now.minusSeconds(3600)));
    create("{\"title\": \"Hidden\", \"published\": false}");

    publicList()
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "max-age=60, public"))
        .andExpect(header().stringValues(HttpHeaders.VARY, hasItem("X-Tenant")))
        .andExpect(jsonPath("$.length()").value(2))
        .andExpect(jsonPath("$[0].title").value("High"))
        .andExpect(jsonPath("$[1].title").value("Low"));
    asManager(get(admin()))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.length()").value(5));
  }

  @Test
  void storefront_repeatWithItsEtag_isNotModified() throws Exception {
    create(announcement("Holiday", null, 0, null, null));
    String etag = publicList().andReturn().getResponse().getHeader(HttpHeaders.ETAG);

    mvc.perform(
            get("/api/v1/locations/{id}/announcements", location)
                .header("X-Tenant", tenant.getSlug())
                .header(HttpHeaders.IF_NONE_MATCH, etag))
        .andExpect(status().isNotModified());
  }

  @Test
  void updateAndDelete_needIfMatchAndAreAudited() throws Exception {
    String id = idOf(create(announcement("Holiday", null, 0, null, null)));

    asManager(
            put("%s/%s".formatted(admin(), id))
                .content(announcement("Changed", null, 0, null, null)))
        .andExpect(status().isPreconditionRequired());
    asManager(
            put("%s/%s".formatted(admin(), id))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(announcement("Changed", "New text", 3, null, null)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.title").value("Changed"));
    asManager(delete("%s/%s".formatted(admin(), id)))
        .andExpect(status().isPreconditionRequired())
        .andExpect(matchesContract());
    asManager(delete("%s/%s".formatted(admin(), id)).header(HttpHeaders.IF_MATCH, "\"1\""))
        .andExpect(status().isNoContent());
    asManager(delete("%s/%s".formatted(admin(), id)).header(HttpHeaders.IF_MATCH, "\"1\""))
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());

    assertThat(auditActions(id))
        .containsExactly("ANNOUNCEMENT_CREATED", "ANNOUNCEMENT_UPDATED", "ANNOUNCEMENT_DELETED");
  }

  @Test
  void updateAndDelete_withStaleVersion_arePreconditionFailedAndChangeNothing() throws Exception {
    String id = idOf(create(announcement("Holiday", null, 0, null, null)));
    asManager(
            put("%s/%s".formatted(admin(), id))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(announcement("Changed", null, 0, null, null)))
        .andExpect(status().isOk());

    asManager(
            put("%s/%s".formatted(admin(), id))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(announcement("Stale", null, 0, null, null)))
        .andExpect(status().isPreconditionFailed())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("PRECONDITION_FAILED"));
    asManager(delete("%s/%s".formatted(admin(), id)).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isPreconditionFailed())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("PRECONDITION_FAILED"));

    asManager(get(admin()))
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].title").value("Changed"));
    assertThat(auditActions(id)).containsExactly("ANNOUNCEMENT_CREATED", "ANNOUNCEMENT_UPDATED");
  }

  @Test
  void create_withoutTextOrEndingBeforeItStarts_isInvalid() throws Exception {
    Instant now = Instant.now();
    for (String body :
        List.of(
            "{\"priority\": 1}",
            "{\"title\": \"  \", \"body\": \" \"}",
            announcement("Backwards", null, 0, now, now.minusSeconds(1)),
            "{\"title\": \"Closed\", \"type\": \"ALERT\", \"promoCode\": \"MOMO10\"}")) {
      asManager(post(admin()).content(body))
          .andExpect(status().isBadRequest())
          .andExpect(matchesContract())
          .andExpect(jsonPath("$.code").value("INVALID_ANNOUNCEMENT"));
    }
  }

  @Test
  void create_badImageOrPriority_isValidationFailed() throws Exception {
    asManager(
            post(admin())
                .content(
                    """
                    {"title": "A", "imageUrl": "http://example.com/a.png", "priority": 1001}
                    """))
        .andExpect(status().isBadRequest())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.errors.length()").value(2));
  }

  @Test
  void create_withoutRules_getsTheTypesDefaults() throws Exception {
    asManager(post(admin()).content(announcement("Holiday", null, 0, null, null)))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.type").value("BAR"))
        .andExpect(jsonPath("$.placement").value("EVERY_PAGE"))
        .andExpect(jsonPath("$.frequency").value("ALWAYS"))
        .andExpect(jsonPath("$.daysOfWeek").isEmpty())
        .andExpect(jsonPath("$.promoCode").doesNotExist())
        .andExpect(jsonPath("$.button").doesNotExist());
    asManager(post(admin()).content("{\"title\": \"Deal\", \"type\": \"OFFER\"}"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.placement").value("HOME_PAGE"))
        .andExpect(jsonPath("$.frequency").value("ONCE_PER_VISIT"));
    asManager(post(admin()).content("{\"title\": \"Storm\", \"type\": \"ALERT\"}"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.placement").value("EVERY_PAGE"))
        .andExpect(jsonPath("$.frequency").value("ONCE_PER_VISIT"));
  }

  @Test
  void announcementFromBeforeTheTypes_isBarOnEveryPage() throws Exception {
    JdbcClient.create(dataSource)
        .sql(
            """
            insert into location_announcements (id, tenant_id, location_id, title)
            values (:id, :tenant, :location, 'Old news')
            """)
        .param("id", UUID.randomUUID())
        .param("tenant", tenant.getId())
        .param("location", UUID.fromString(location))
        .update();

    publicList()
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$[0].title").value("Old news"))
        .andExpect(jsonPath("$[0].type").value("BAR"))
        .andExpect(jsonPath("$[0].placement").value("EVERY_PAGE"))
        .andExpect(jsonPath("$[0].frequency").value("ALWAYS"));
  }

  @Test
  void create_buttonToAnotherSite_isRefused() throws Exception {
    for (String path :
        List.of("https://evil.example", "//evil.example", "/\\\\evil.example", "menu", "")) {
      asManager(
              post(admin())
                  .content(
                      """
                      {"title": "A", "button": {"label": "Go", "path": "%s"}}
                      """
                          .formatted(path)))
          .andExpect(status().isBadRequest())
          .andExpect(matchesContract())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
          .andExpect(jsonPath("$.errors[0].field").value("button.path"));
    }
  }

  @Test
  void create_pastTheLimit_isConflict() throws Exception {
    for (int i = 0; i < 20; i++) {
      create(announcement("News %d".formatted(i), null, 0, null, null));
    }

    asManager(post(admin()).content(announcement("One more", null, 0, null, null)))
        .andExpect(status().isConflict())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("ANNOUNCEMENT_LIMIT_REACHED"));
  }

  @Test
  @SuppressWarnings("try")
  void create_concurrentlyAtTheLimit_neverPassesIt() throws Exception {
    for (int i = 1; i < Announcement.MAX_PER_LOCATION; i++) {
      create(announcement("News %d".formatted(i), null, 0, null, null));
    }
    UUID locationId = UUID.fromString(location);
    int adds = 5;
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(adds);
    try {
      List<Future<Boolean>> results = new ArrayList<>();
      for (int i = 0; i < adds; i++) {
        Announcement.Content content =
            new Announcement.Content(
                "Race %d".formatted(i),
                null,
                null,
                0,
                true,
                null,
                null,
                AnnouncementDisplay.defaultsFor(AnnouncementType.BAR),
                null,
                null);
        results.add(
            pool.submit(() -> {
              start.await();
              try (TenantContext.Scope scope = TenantContext.open(tenant.getId())) {
                announcements.create(locationId, content);
                return true;
              } catch (DomainException refused) {
                return false;
              }
            }));
      }
      start.countDown();
      int added = 0;
      for (Future<Boolean> result : results) {
        added += result.get(30, TimeUnit.SECONDS) ? 1 : 0;
      }

      assertThat(added).isOne();
      asManager(get(admin()))
          .andExpect(jsonPath("$.length()").value(Announcement.MAX_PER_LOCATION));
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void unknownLocation_isNotFound() throws Exception {
    UUID unknown = UUID.randomUUID();
    mvc.perform(
            get("/api/v1/locations/{id}/announcements", unknown)
                .header("X-Tenant", tenant.getSlug()))
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
    as("OWNER", get("/api/v1/admin/locations/%s/announcements".formatted(unknown)))
        .andExpect(status().isNotFound());
    asManager(
            put("%s/%s".formatted(admin(), unknown))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(announcement("A", null, 0, null, null)))
        .andExpect(status().isNotFound());
  }

  @Test
  void managerOfAnotherLocation_isRefusedThisLocationsAnnouncements() throws Exception {
    String id = idOf(create(announcement("Holiday", null, 0, null, null)));
    UUID elsewhere =
        TestStaff.assignedTo(
            JdbcClient.create(dataSource),
            tenant.getId(),
            TestLocations.insert(JdbcClient.create(dataSource), tenant.getId()));

    for (MockHttpServletRequestBuilder request :
        List.of(
            get(admin()),
            post(admin()).content(announcement("Other", null, 0, null, null)),
            put("%s/%s".formatted(admin(), id))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(announcement("Changed", null, 0, null, null)),
            delete("%s/%s".formatted(admin(), id)))) {
      as("MANAGER", elsewhere, request)
          .andExpect(status().isForbidden())
          .andExpect(matchesContract())
          .andExpect(jsonPath("$.code").value("LOCATION_NOT_ASSIGNED"));
    }
    as("OWNER", get(admin()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].title").value("Holiday"));
  }

  private ResultActions publicList() throws Exception {
    return mvc.perform(
        get("/api/v1/locations/{id}/announcements", location).header("X-Tenant", tenant.getSlug()));
  }

  private MvcResult create(String body) throws Exception {
    return asManager(post(admin()).content(body)).andExpect(status().isCreated()).andReturn();
  }

  private String admin() {
    return "/api/v1/admin/locations/%s/announcements".formatted(location);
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
                        {"slug": "main", "name": "Main",
                         "address": {"line1": "1 Main St", "city": "Austin", "region": "TX",
                                     "postalCode": "78701", "countryCode": "US"},
                         "phone": "+15125550123", "timeZone": "America/Chicago",
                         "currency": "USD", "orderPrefix": "M-"}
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

  private List<String> auditActions(String id) {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select action from audit_events where target_type = 'announcement'
            and target_id = :id order by created_at, id
            """)
        .param("id", id)
        .query(String.class)
        .list();
  }

  private String announcement(
      String title, String body, int priority, Instant startsAt, Instant endsAt) {
    StringBuilder text = new StringBuilder("{\"title\": ").append(quoted(title));
    if (body != null) {
      text.append(", \"body\": ").append(quoted(body));
    }
    text.append(", \"priority\": ").append(priority);
    if (startsAt != null) {
      text.append(", \"startsAt\": \"").append(startsAt).append('"');
    }
    if (endsAt != null) {
      text.append(", \"endsAt\": \"").append(endsAt).append('"');
    }
    return text.append('}').toString();
  }

  private String quoted(String text) {
    return json.writeValueAsString(text);
  }
}
