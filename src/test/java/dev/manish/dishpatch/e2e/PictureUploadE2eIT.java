package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.FakeImageStore;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Uploaded pictures on menu items, the logo and announcements (KAN-317). */
class PictureUploadE2eIT extends ApiE2eTest {

  private static final Map<String, Object> PHOTO =
      Map.of("contentType", "image/jpeg", "bytes", 50_000);

  @Autowired private FakeImageStore store;
  @Autowired private JdbcClient jdbc;
  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @Test
  void owner_putsPicturesOnAnItem_andReplacingOrRemovingOneDeletesIt() {
    Tenant tenant = newTenant();
    ApiSession owner = signIn(tenant, Role.OWNER);
    String category =
        json(owner.post("/api/v1/menu/categories", Map.of("name", "Mains"))).get("id").asString();
    String item =
        "/api/v1/menu/items/%s"
            .formatted(
                json(owner.post(
                        "/api/v1/menu/items",
                        Map.of("categoryId", category, "name", "Momo", "price", "12.00")))
                    .get("id")
                    .asString());

    String first = upload(owner, item, "image");
    JsonNode shown = json(attach(owner, item, "image", first, "*"));
    assertThat(shown.get("imageUrl").asString()).isEqualTo(FakeImageStore.urlOf(first));

    String second = upload(owner, item, "image");
    attach(owner, item, "image", second, "*").expectStatus().isOk();
    awaitDeleted(first);

    // Saving the form with the picture's own address keeps the upload; clearing it deletes it.
    patchImage(owner, item, "{\"imageUrl\": \"%s\"}".formatted(FakeImageStore.urlOf(second)));
    // A wrong delete is either still queued or has already run.
    assertThat(queuedDeletes(second)).isZero();
    assertThat(store.deleted()).doesNotContain(second);
    patchImage(owner, item, "{\"imageUrl\": null}");
    awaitDeleted(second);
  }

  @Test
  void refusedPictures_neverShow() {
    Tenant tenant = newTenant();
    ApiSession owner = signIn(tenant, Role.OWNER);
    String branding = "/api/v1/admin/branding";

    expectCode(
        owner.post(
            "%s/logo-uploads".formatted(branding),
            Map.of("contentType", "image/heic", "bytes", 1000)),
        422,
        "INVALID_IMAGE");
    String renamed = signed(owner, branding, "logo");
    store.upload(renamed, "", 1000, 0, 0);
    expectCode(attach(owner, branding, "logo", renamed, "*"), 422, "INVALID_IMAGE");
    assertThat(store.deleted()).contains(renamed);
    expectCode(attach(owner, branding, "logo", renamed, "*"), 422, "IMAGE_NOT_FOUND");

    String logo = upload(owner, branding, "logo");
    expectCode(attach(owner, branding, "logo", logo, "\"9\""), 412, "PRECONDITION_FAILED");
    Tenant other = newTenant();
    expectCode(
        attach(signIn(other, Role.OWNER), branding, "logo", logo, "*"), 422, "IMAGE_NOT_FOUND");
    attach(signIn(tenant, Role.MANAGER), branding, "logo", logo, "*").expectStatus().isForbidden();
    assertThat(logoSeenBy(tenant)).isNull();
  }

  @Test
  void ownerAndOperator_changeTheLogo_andVisitorsSeeIt() {
    Tenant tenant = newTenant();
    ApiSession owner = signIn(tenant, Role.OWNER);
    String ownersLogo = upload(owner, "/api/v1/admin/branding", "logo");
    attach(owner, "/api/v1/admin/branding", "logo", ownersLogo, "\"0\"").expectStatus().isOk();
    assertThat(logoSeenBy(tenant)).isEqualTo(FakeImageStore.urlOf(ownersLogo));

    String email = newEmail();
    operators.saveAndFlush(
        new Operator(
            email, passwordEncoder.encode(PASSWORD), TestData.fullName(), OperatorRole.ADMIN));
    ApiSession operator = browser(newTenant());
    operator.signInAsOperator(email, PASSWORD);
    String branding = "/api/v1/platform/tenants/%s/branding".formatted(tenant.getId());
    String operatorsLogo = upload(operator, branding, "logo");
    assertThat(operatorsLogo).startsWith("dishpatch/%s/logo/".formatted(tenant.getId()));
    attach(operator, branding, "logo", operatorsLogo, "\"1\"").expectStatus().isOk();

    assertThat(logoSeenBy(tenant)).isEqualTo(FakeImageStore.urlOf(operatorsLogo));
    awaitDeleted(ownersLogo);
  }

  @Test
  void sitePicture_goesIntoTheDraftByItsAddress_andOnlyOnItsOwnSite() {
    Tenant tenant = newTenant();
    ApiSession owner = signIn(tenant, Role.OWNER);
    String design = "/api/v1/admin/site-design";
    String picture = upload(owner, design, "image");
    assertThat(picture).startsWith("dishpatch/%s/site-design/".formatted(tenant.getId()));
    Map<String, String> uploaded = Map.of("publicId", picture);

    String url =
        json(owner.post("%s/images".formatted(design), uploaded)).get("imageUrl").asString();

    assertThat(url).isEqualTo(FakeImageStore.urlOf(picture));
    json(
        owner.send(
            HttpMethod.PUT,
            "%s/draft".formatted(design),
            Map.of("top", Map.of("imageUrls", List.of(url))),
            headers -> headers.setIfMatch("\"0\"")));
    expectCode(
        signIn(newTenant(), Role.OWNER).post("%s/images".formatted(design), uploaded),
        422,
        "IMAGE_NOT_FOUND");
  }

  @Test
  void announcementPicture_showsToVisitors_andGoesWithTheAnnouncement() {
    Tenant tenant = newTenant();
    UUID location = TestLocations.insert(jdbc, tenant.getId());
    ApiSession owner = signIn(tenant, Role.OWNER);
    String announcements = "/api/v1/admin/locations/%s/announcements".formatted(location);
    String announcement =
        "%s/%s"
            .formatted(
                announcements,
                json(owner.post(announcements, Map.of("title", "Momo Monday")))
                    .get("id")
                    .asString());

    String picture = upload(owner, announcement, "image");
    attach(owner, announcement, "image", picture, "\"0\"").expectStatus().isOk();

    browser(tenant)
        .get("/api/v1/locations/%s/announcements".formatted(location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].imageUrl")
        .isEqualTo(FakeImageStore.urlOf(picture));
    expectCode(
        signIn(newTenant(), Role.OWNER).post("%s/image-uploads".formatted(announcement), PHOTO),
        404,
        "NOT_FOUND");

    owner
        .send(HttpMethod.DELETE, announcement, null, headers -> headers.setIfMatch("*"))
        .expectStatus()
        .isNoContent();
    awaitDeleted(picture);
  }

  private ApiSession signIn(Tenant tenant, Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  /** Signs an upload and sends a good picture, as the browser does. */
  private String upload(ApiSession session, String resource, String kind) {
    String publicId = signed(session, resource, kind);
    store.upload(publicId, "image/jpeg", 50_000, 1200, 800);
    return publicId;
  }

  private static String signed(ApiSession session, String resource, String kind) {
    return json(session.post("%s/%s-uploads".formatted(resource, kind), PHOTO))
        .get("publicId")
        .asString();
  }

  private static ResponseSpec attach(
      ApiSession session, String resource, String kind, String publicId, String ifMatch) {
    return session.send(
        HttpMethod.PUT,
        "%s/%s".formatted(resource, kind),
        Map.of("publicId", publicId),
        headers -> headers.set(HttpHeaders.IF_MATCH, ifMatch));
  }

  private static void patchImage(ApiSession session, String item, String patch) {
    session
        .send(
            HttpMethod.PATCH,
            item,
            JsonMapper.shared().readTree(patch),
            headers -> {
              headers.setContentType(MediaType.valueOf("application/merge-patch+json"));
              headers.setIfMatch("*");
            })
        .expectStatus()
        .isOk();
  }

  private String logoSeenBy(Tenant tenant) {
    JsonNode branding = json(browser(tenant).get("/api/v1/client-config")).path("branding");
    return branding.has("logoUrl") ? branding.get("logoUrl").asString() : null;
  }

  private int queuedDeletes(String publicId) {
    return jdbc.sql("select count(*) from scheduled_tasks where task_instance = :id")
        .param("id", publicId.replace('/', ':'))
        .query(Integer.class)
        .single();
  }

  private void awaitDeleted(String publicId) {
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(() -> assertThat(store.deleted()).contains(publicId));
  }

  private static void expectCode(ResponseSpec response, int status, String code) {
    response.expectStatus().isEqualTo(status).expectBody().jsonPath("$.code").isEqualTo(code);
  }

  private static JsonNode json(ResponseSpec response) {
    return JsonMapper.shared()
        .readTree(
            response
                .expectStatus()
                .is2xxSuccessful()
                .expectBody()
                .returnResult()
                .getResponseBody());
  }
}
