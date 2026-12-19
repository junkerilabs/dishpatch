package dev.manish.dishpatch.location.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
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
    tenant = tenants.save(new Tenant("photo-" + UUID.randomUUID(), "Photos"));
    location = createLocation();
    folder = "dishpatch/" + tenant.getId() + "/locations/" + location;
  }

  @Test
  void sign_givesParametersForTheLocationsOwnFolder() throws Exception {
    as("MANAGER", post(admin() + "/image-uploads"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.folder").value(folder))
        .andExpect(jsonPath("$.allowedFormats").value("jpg,png,webp"))
        .andExpect(jsonPath("$.signature").value("test-signature"));
  }

  @Test
  void attach_showsThePhotoAndReplacingItDeletesTheOldOne() throws Exception {
    store.upload(folder + "/first", "png", 1000, 800, 600);
    store.upload(folder + "/second", "webp", 2000, 1200, 900);

    as("MANAGER", attach(folder + "/first"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(
            jsonPath("$.imageUrl")
                .value("https://res.cloudinary.example/" + folder + "/first.png"));
    mvc.perform(get("/api/v1/locations/{id}", location).header("X-Tenant", tenant.getSlug()))
        .andExpect(jsonPath("$.imageUrl").value(endsWith("/first.png")));

    as("MANAGER", attach(folder + "/second")).andExpect(status().isOk());

    verify(uploads).scheduleDelete(folder + "/first");
    verify(uploads, never()).scheduleDelete(folder + "/second");
    assertThat(auditActions()).contains("LOCATION_IMAGE_CHANGED");
  }

  @Test
  void remove_clearsThePhotoAndDeletesIt() throws Exception {
    store.upload(folder + "/only", "jpg", 1000, 100, 100);
    as("MANAGER", attach(folder + "/only")).andExpect(status().isOk());

    as("MANAGER", delete(admin() + "/image"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.imageUrl").doesNotExist());

    verify(uploads).scheduleDelete(folder + "/only");
    assertThat(auditActions()).contains("LOCATION_IMAGE_REMOVED");
  }

  @Test
  void attach_uploadFromAnotherFolder_isNotFound() throws Exception {
    String elsewhere = "dishpatch/" + UUID.randomUUID() + "/locations/" + location + "/x";
    store.upload(elsewhere, "png", 1000, 100, 100);

    for (String publicId : List.of(elsewhere, folder + "/missing", folder + "/../other/x")) {
      as("MANAGER", attach(publicId))
          .andExpect(status().isUnprocessableContent())
          .andExpect(jsonPath("$.code").value("IMAGE_NOT_FOUND"));
    }
  }

  @Test
  void attach_tooLargeOrWrongFormat_isRefusedAndDeleted() throws Exception {
    store.upload(folder + "/huge", "png", 6L * 1024 * 1024, 100, 100);
    store.upload(folder + "/wide", "png", 1000, 6001, 100);
    store.upload(folder + "/vector", "svg", 1000, 100, 100);

    for (String name : List.of("huge", "wide", "vector")) {
      as("MANAGER", attach(folder + "/" + name))
          .andExpect(status().isUnprocessableContent())
          .andExpect(jsonPath("$.code").value("INVALID_IMAGE"));
    }
    assertThat(store.deleted()).contains(folder + "/huge", folder + "/wide", folder + "/vector");
  }

  @Test
  void attach_withoutPublicId_failsValidation() throws Exception {
    as("MANAGER", put(admin() + "/image").content("{}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void unknownLocation_isNotFound() throws Exception {
    as("MANAGER", post("/api/v1/admin/locations/" + UUID.randomUUID() + "/image-uploads"))
        .andExpect(status().isNotFound());
  }

  private static org.hamcrest.Matcher<String> endsWith(String suffix) {
    return org.hamcrest.Matchers.endsWith(suffix);
  }

  private MockHttpServletRequestBuilder attach(String publicId) {
    return put(admin() + "/image").content("{\"publicId\": \"" + publicId + "\"}");
  }

  private String admin() {
    return "/api/v1/admin/locations/" + location;
  }

  private String createLocation() throws Exception {
    MvcResult result =
        as("OWNER", post("/api/v1/admin/locations").content(LOCATION))
            .andExpect(status().isCreated())
            .andReturn();
    return json.readTree(result.getResponse().getContentAsString()).get("id").asString();
  }

  private ResultActions as(String role, MockHttpServletRequestBuilder request) throws Exception {
    String token =
        tokens
            .issueForTenant(TokenAudience.STAFF, UUID.randomUUID(), tenant.getId(), List.of(role))
            .value();
    return mvc.perform(
        request
            .header("X-Tenant", tenant.getSlug())
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  private List<String> auditActions() {
    return JdbcClient.create(dataSource)
        .sql(
            "select action from audit_events where target_type = 'location'"
                + " and target_id = :id order by created_at, id")
        .param("id", location)
        .query(String.class)
        .list();
  }
}
