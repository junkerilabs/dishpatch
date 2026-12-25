package dev.manish.dishpatch.review.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.hamcrest.Matchers;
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

/**
 * The review endpoints through the whole filter chain against Postgres (KAN-148). Each test uses
 * its own tenants, so nothing is cleaned up.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class ReviewControllerIT {

  private static final String MERGE_PATCH = "application/merge-patch+json";

  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;

  private JdbcClient jdbc;
  private Tenant owner;
  private Tenant other;

  /** A tenant with one location. */
  private record Tenant(UUID id, String slug, UUID locationId) {}

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    owner = newTenant();
    other = newTenant();
  }

  @Test
  void add_asManager_isCreatedWithTag_andAnyoneReadsTheListNewestFirst() throws Exception {
    add(owner, "MANAGER", review("Old", 3, "2026-10-01T12:00:00Z"))
        .andExpect(status().isCreated())
        .andExpect(
            header()
                .string(HttpHeaders.LOCATION, Matchers.startsWith("%s/".formatted(reviews(owner)))))
        .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
        .andExpect(jsonPath("$.reviewerName").value("Old"))
        .andExpect(jsonPath("$.hidden").value(false))
        .andExpect(matchesContract());
    add(owner, "OWNER", review("New", 5, "2026-11-01T12:00:00Z")).andExpect(status().isCreated());

    mvc.perform(anonymous(owner, get(reviews(owner))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].reviewerName").value("New"))
        .andExpect(jsonPath("$.content[1].reviewerName").value("Old"))
        .andExpect(jsonPath("$.page.totalElements").value(2))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "max-age=300, public"))
        .andExpect(header().stringValues(HttpHeaders.VARY, Matchers.hasItem("X-Tenant")))
        .andExpect(matchesContract());
  }

  @Test
  void hide_withCurrentTag_leavesItOutOfThePublicList_butManagersStillSeeIt() throws Exception {
    String id = addedId(owner, review("Ana", 1, "2026-11-01T12:00:00Z"));

    mvc.perform(
            as(owner, "MANAGER", patch(REVIEW, owner.locationId(), id))
                .contentType(MERGE_PATCH)
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content("{\"hidden\": true}"))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.hidden").value(true))
        .andExpect(matchesContract());

    mvc.perform(anonymous(owner, get(reviews(owner))))
        .andExpect(jsonPath("$.page.totalElements").value(0));
    mvc.perform(as(owner, "MANAGER", get(reviews(owner)).param("includeHidden", "true")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].hidden").value(true))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, Matchers.containsString("no-store")))
        .andExpect(matchesContract());
    mvc.perform(as(owner, "MANAGER", get(REVIEW, owner.locationId(), id)))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(matchesContract());
  }

  @Test
  void patch_emptyChange_keepsTheReview() throws Exception {
    String id = addedId(owner, review("Ana", 4, "2026-11-01T12:00:00Z"));

    mvc.perform(
            as(owner, "MANAGER", patch(REVIEW, owner.locationId(), id))
                .contentType(MERGE_PATCH)
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content("{}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.hidden").value(false));
  }

  @Test
  void patch_staleOrMissingTag_isRefused() throws Exception {
    String id = addedId(owner, review("Ana", 4, "2026-11-01T12:00:00Z"));

    mvc.perform(
            as(owner, "MANAGER", patch(REVIEW, owner.locationId(), id))
                .contentType(MERGE_PATCH)
                .header(HttpHeaders.IF_MATCH, "\"7\"")
                .content("{\"hidden\": true}"))
        .andExpect(status().isPreconditionFailed())
        .andExpect(matchesContract());
    mvc.perform(
            as(owner, "MANAGER", patch(REVIEW, owner.locationId(), id))
                .contentType(MERGE_PATCH)
                .content("{\"hidden\": true}"))
        .andExpect(status().isPreconditionRequired())
        .andExpect(matchesContract());
  }

  @Test
  void includeHidden_isForManagersOnly() throws Exception {
    mvc.perform(anonymous(owner, get(reviews(owner)).param("includeHidden", "true")))
        .andExpect(status().isUnauthorized());
    mvc.perform(as(owner, "STAFF", get(reviews(owner)).param("includeHidden", "true")))
        .andExpect(status().isForbidden());
  }

  @Test
  void add_invalidRating_isValidationFailure() throws Exception {
    add(owner, "MANAGER", review("Ana", 6, "2026-11-01T12:00:00Z"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.detail").value(Matchers.startsWith("rating")))
        .andExpect(matchesContract());
  }

  @Test
  void add_futureDate_isRefused_soNoReviewStaysOnTop() throws Exception {
    add(owner, "OWNER", review("Pinned", 5, Instant.now().plus(Duration.ofHours(1)).toString()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.detail").value(Matchers.startsWith("reviewedAt")))
        .andExpect(matchesContract());

    mvc.perform(anonymous(owner, get(reviews(owner))))
        .andExpect(jsonPath("$.page.totalElements").value(0));
  }

  @Test
  void eachModerationStep_isAudited_withoutTheWritersNameOrWords() throws Exception {
    String id = addedId(owner, review("Ana", 1, "2026-11-01T12:00:00Z"));
    setHidden(id, 0, true);
    setHidden(id, 1, true);
    setHidden(id, 1, false);
    mvc.perform(as(owner, "MANAGER", delete(REVIEW, owner.locationId(), id)))
        .andExpect(status().isNoContent());

    assertThat(
            jdbc.sql(
                    """
                    select action || ' ' || detail from audit_events
                    where tenant_id = ? and target_type = 'review' and target_id = ?
                      and actor_id is not null
                    order by created_at, id
                    """)
                .params(owner.id(), id)
                .query(String.class)
                .list())
        .extracting(line -> line.replace("1 of 5 stars, from GOOGLE, written ", ""))
        .containsExactly(
            "REVIEW_ADDED 2026-11-01T12:00:00Z",
            "REVIEW_HIDDEN 2026-11-01T12:00:00Z",
            "REVIEW_SHOWN 2026-11-01T12:00:00Z",
            "REVIEW_REMOVED 2026-11-01T12:00:00Z");
  }

  private void setHidden(String id, int version, boolean hidden) throws Exception {
    mvc.perform(
            as(owner, "MANAGER", patch(REVIEW, owner.locationId(), id))
                .contentType(MERGE_PATCH)
                .header(HttpHeaders.IF_MATCH, "\"%d\"".formatted(version))
                .content("{\"hidden\": %s}".formatted(hidden)))
        .andExpect(status().isOk());
  }

  @Test
  void add_asStaff_isRefused() throws Exception {
    add(owner, "STAFF", review("Ana", 5, "2026-11-01T12:00:00Z")).andExpect(status().isForbidden());
  }

  @Test
  void unknownOrArchivedLocation_isNotFound() throws Exception {
    mvc.perform(anonymous(owner, get("/api/v1/locations/{id}/reviews", UUID.randomUUID())))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(matchesContract());

    TestLocations.archive(jdbc, owner.locationId());
    add(owner, "MANAGER", review("Ana", 5, "2026-11-01T12:00:00Z"))
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
  }

  @Test
  void archivedLocation_reviewsById_areNotFound() throws Exception {
    String id = addedId(owner, review("Ana", 5, "2026-11-01T12:00:00Z"));
    TestLocations.archive(jdbc, owner.locationId());

    mvc.perform(as(owner, "MANAGER", get(REVIEW, owner.locationId(), id)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(matchesContract());
    mvc.perform(
            as(owner, "MANAGER", patch(REVIEW, owner.locationId(), id))
                .contentType(MERGE_PATCH)
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content("{\"hidden\": true}"))
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
    mvc.perform(as(owner, "MANAGER", delete(REVIEW, owner.locationId(), id)))
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
  }

  @Test
  void anotherTenantsLocationAndReview_areNotFound() throws Exception {
    String id = addedId(owner, review("Ana", 5, "2026-11-01T12:00:00Z"));

    mvc.perform(anonymous(other, get("/api/v1/locations/{l}/reviews", owner.locationId())))
        .andExpect(status().isNotFound());
    mvc.perform(
            as(other, "OWNER", get("/api/v1/locations/{l}/reviews/{r}", other.locationId(), id)))
        .andExpect(status().isNotFound());
    mvc.perform(
            as(other, "OWNER", delete("/api/v1/locations/{l}/reviews/{r}", other.locationId(), id)))
        .andExpect(status().isNotFound());
    mvc.perform(as(owner, "MANAGER", get(REVIEW, owner.locationId(), id)))
        .andExpect(status().isOk());
  }

  @Test
  void remove_asManager_deletesTheReview() throws Exception {
    String id = addedId(owner, review("Ana", 5, "2026-11-01T12:00:00Z"));

    mvc.perform(as(owner, "MANAGER", delete(REVIEW, owner.locationId(), id)))
        .andExpect(status().isNoContent());

    mvc.perform(as(owner, "MANAGER", get(REVIEW, owner.locationId(), id)))
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
  }

  @Test
  void list_sortedByAnUnlistedProperty_isBadRequest() throws Exception {
    mvc.perform(anonymous(owner, get(reviews(owner)).param("sort", "rating")))
        .andExpect(status().isBadRequest());
  }

  @Test
  void managerOfAnotherLocation_cannotSeeHiddenReviews() throws Exception {
    UUID elsewhere = TestStaff.assignedTo(jdbc, owner.id(), TestLocations.insert(jdbc, owner.id()));
    String token =
        tokens
            .issueForTenant(TokenAudience.STAFF, elsewhere, owner.id(), List.of("MANAGER"), true)
            .value();

    mvc.perform(
            get(reviews(owner))
                .param("includeHidden", "true")
                .header("X-Tenant", owner.slug())
                .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token)))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("LOCATION_NOT_ASSIGNED"));
  }

  private Tenant newTenant() {
    UUID id = UUID.randomUUID();
    String slug = "reviews-" + id;
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(id, slug, slug)
        .update();
    return new Tenant(id, slug, TestLocations.insert(jdbc, id));
  }

  private static final String REVIEW = "/api/v1/locations/{locationId}/reviews/{reviewId}";

  private static String reviews(Tenant tenant) {
    return "/api/v1/locations/%s/reviews".formatted(tenant.locationId());
  }

  private static String review(String name, int rating, String reviewedAt) {
    return ("{\"reviewerName\": \"%s\", \"rating\": %d, \"body\": \"Thoughts.\","
            + " \"reviewedAt\": \"%s\", \"source\": \"GOOGLE\"}")
        .formatted(name, rating, reviewedAt);
  }

  private ResultActions add(Tenant tenant, String role, String body) throws Exception {
    return mvc.perform(
        as(tenant, role, post(reviews(tenant)))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private String addedId(Tenant tenant, String body) throws Exception {
    MvcResult result = add(tenant, "MANAGER", body).andExpect(status().isCreated()).andReturn();
    return JsonMapper.shared()
        .readTree(result.getResponse().getContentAsString())
        .get("id")
        .asString();
  }

  private static MockHttpServletRequestBuilder anonymous(
      Tenant tenant, MockHttpServletRequestBuilder request) {
    return request.header("X-Tenant", tenant.slug());
  }

  private MockHttpServletRequestBuilder as(
      Tenant tenant, String role, MockHttpServletRequestBuilder request) {
    // Staff and managers work at the tenant's location; owners act at every location (BR-007).
    UUID userId =
        "OWNER".equals(role)
            ? UUID.randomUUID()
            : TestStaff.assignedTo(jdbc, tenant.id(), tenant.locationId());
    String token =
        tokens
            .issueForTenant(TokenAudience.STAFF, userId, tenant.id(), List.of(role), true)
            .value();
    return request
        .header("X-Tenant", tenant.slug())
        .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token));
  }
}
