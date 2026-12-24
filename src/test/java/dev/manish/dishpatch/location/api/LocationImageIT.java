package dev.manish.dishpatch.location.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.media.ImageUploads;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.FakeImageStore;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.util.List;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/** Location photos uploaded straight to the image store, then attached (KAN-82). */
@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresContainerConfiguration.class, FakeImageStore.Config.class})
class LocationImageIT {

  private static final String LOCATION =
      """
      {"slug": "main", "name": "Main",
       "address": {"line1": "1 Main St", "city": "Austin", "region": "TX",
                   "postalCode": "78701", "countryCode": "US"},
       "phone": "+15125550123", "timeZone": "America/Chicago",
       "currency": "USD", "orderPrefix": "M-"}
      """;

  private static final String PHOTO = "{\"contentType\": \"image/jpeg\", \"bytes\": 1000}";

  private static final String AUDIT_ACTIONS =
      """
      select action from audit_events where target_type = 'location'
       and target_id = :id order by created_at, id
      """;

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenants;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;
  @Autowired private FakeImageStore store;

  // Every cached test context runs a scheduler on the same database, so another one may run the
  // delete task; the test checks that the delete is scheduled, and ImageUploadsTest the rest.
  @MockitoSpyBean private ImageUploads uploads;

  private Tenant tenant;
  private String location;
  private String folder;

  @BeforeEach
  void setUp() throws Exception {
    tenant = tenants.save(new Tenant("photo-%s".formatted(UUID.randomUUID()), "Photos"));
    location = createLocation();
    folder = "dishpatch/%s/locations/%s".formatted(tenant.getId(), location);
  }

  @Test
  void sign_givesAnUploadIntoTheLocationsOwnFolder() throws Exception {
    as("MANAGER", post(admin("image-uploads")).content(PHOTO))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.publicId").value(startsWith("%s/".formatted(folder))))
        .andExpect(jsonPath("$.uploadUrl").value(startsWith("https://bucket.example/")))
        .andExpect(jsonPath("$.contentType").value("image/jpeg"))
        .andExpect(jsonPath("$.expiresAt").value("2026-12-24T12:10:00.000Z"));
  }

  @Test
  void sign_typeOrSizeNotAllowed_isRefusedWithTheLimits() throws Exception {
    for (String file :
        List.of(
            "{\"contentType\": \"image/heic\", \"bytes\": 1000}",
            "{\"contentType\": \"image/png\", \"bytes\": 10485761}")) {
      as("MANAGER", post(admin("image-uploads")).content(file))
          .andExpect(status().isUnprocessableContent())
          .andExpect(matchesContract())
          .andExpect(jsonPath("$.code").value("INVALID_IMAGE"))
          .andExpect(
              jsonPath("$.detail")
                  .value(
                      "Send a JPEG, PNG or WebP picture of at most 10 MB and 10000 pixels on each"
                          + " side"));
    }
    as("MANAGER", post(admin("image-uploads")).content("{\"contentType\": \"image/png\"}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void attach_showsThePhotoAndReplacingItDeletesTheOldOne() throws Exception {
    store.upload(image("first"), "image/png", 1000, 800, 600);
    store.upload(image("second"), "image/webp", 2000, 1200, 900);

    as("MANAGER", attach(image("first")))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.imageUrl").value(FakeImageStore.urlOf(image("first"))));
    mvc.perform(get("/api/v1/locations/{id}", location).header("X-Tenant", tenant.getSlug()))
        .andExpect(jsonPath("$.imageUrl").value(endsWith("/first")));

    as("MANAGER", attach(image("second"))).andExpect(status().isOk());

    verify(uploads).scheduleDelete(image("first"));
    verify(uploads, never()).scheduleDelete(image("second"));
    assertThat(auditActions()).contains("LOCATION_IMAGE_CHANGED");
  }

  @Test
  void remove_clearsThePhotoAndDeletesIt() throws Exception {
    store.upload(image("only"), "image/jpeg", 1000, 100, 100);
    as("MANAGER", attach(image("only"))).andExpect(status().isOk());

    as("MANAGER", delete(admin("image")))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.imageUrl").doesNotExist());

    verify(uploads).scheduleDelete(image("only"));
    assertThat(auditActions()).contains("LOCATION_IMAGE_REMOVED");
  }

  @Test
  void attach_uploadFromAnotherFolder_isNotFound() throws Exception {
    String elsewhere = "dishpatch/%s/locations/%s/x".formatted(UUID.randomUUID(), location);
    store.upload(elsewhere, "image/png", 1000, 100, 100);

    for (String publicId : List.of(elsewhere, image("missing"), image("../other/x"))) {
      as("MANAGER", attach(publicId))
          .andExpect(status().isUnprocessableContent())
          .andExpect(jsonPath("$.code").value("IMAGE_NOT_FOUND"));
    }
  }

  @Test
  void attach_tooLargeOrWrongFormat_isRefusedAndDeleted() throws Exception {
    store.upload(image("huge"), "image/png", 11L * 1024 * 1024, 100, 100);
    store.upload(image("wide"), "image/png", 1000, 10_001, 100);
    store.upload(image("vector"), "image/svg+xml", 1000, 100, 100);

    for (String name : List.of("huge", "wide", "vector")) {
      as("MANAGER", attach(image(name)))
          .andExpect(status().isUnprocessableContent())
          .andExpect(jsonPath("$.code").value("INVALID_IMAGE"));
    }
    assertThat(store.deleted()).contains(image("huge"), image("wide"), image("vector"));
  }

  @Test
  void attach_withoutPublicId_failsValidation() throws Exception {
    as("MANAGER", put(admin("image")).content("{}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void unknownLocation_isNotFound() throws Exception {
    as(
            "OWNER",
            post("/api/v1/admin/locations/%s/image-uploads".formatted(UUID.randomUUID()))
                .content(PHOTO))
        .andExpect(status().isNotFound());
  }

  @Test
  void managerOfAnotherLocation_isRefusedThisLocationsPhoto() throws Exception {
    store.upload(image("first"), "image/png", 1000, 800, 600);
    JdbcClient jdbc = JdbcClient.create(dataSource);
    UUID elsewhere =
        TestStaff.assignedTo(jdbc, tenant.getId(), TestLocations.insert(jdbc, tenant.getId()));

    for (MockHttpServletRequestBuilder request :
        List.of(
            post(admin("image-uploads")).content(PHOTO),
            attach(image("first")),
            delete(admin("image")))) {
      as("MANAGER", elsewhere, request)
          .andExpect(status().isForbidden())
          .andExpect(matchesContract())
          .andExpect(jsonPath("$.code").value("LOCATION_NOT_ASSIGNED"));
    }
    verify(uploads, never()).scheduleDelete(image("first"));
    as("OWNER", attach(image("first"))).andExpect(status().isOk());
  }

  private MockHttpServletRequestBuilder attach(String publicId) {
    return put(admin("image")).content("{\"publicId\": \"%s\"}".formatted(publicId));
  }

  private String image(String name) {
    return "%s/%s".formatted(folder, name);
  }

  private String admin(String path) {
    return "/api/v1/admin/locations/%s/%s".formatted(location, path);
  }

  private String createLocation() throws Exception {
    MvcResult result =
        as("OWNER", post("/api/v1/admin/locations").content(LOCATION))
            .andExpect(status().isCreated())
            .andReturn();
    return json.readTree(result.getResponse().getContentAsString()).get("id").asString();
  }

  /** Owners act at every location; a manager is assigned to the test's location (BR-007). */
  private ResultActions as(String role, MockHttpServletRequestBuilder request) throws Exception {
    UUID userId =
        "MANAGER".equals(role)
            ? TestStaff.assignedTo(
                JdbcClient.create(dataSource), tenant.getId(), UUID.fromString(location))
            : UUID.randomUUID();
    return as(role, userId, request);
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

  private List<String> auditActions() {
    return JdbcClient.create(dataSource)
        .sql(AUDIT_ACTIONS)
        .param("id", location)
        .query(String.class)
        .list();
  }
}
