package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.json.JsonMapper;

/**
 * An operator picks a restaurant's look, its owner writes the home page, previews it by a private
 * link and publishes it, an operator arranges its sections, and the storefront follows each step
 * (KAN-311, KAN-344).
 */
class SiteDesignE2eIT extends ApiE2eTest {

  private static final String PUBLIC = "/api/v1/site-design";
  private static final String ADMIN = "/api/v1/admin/site-design";

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @Test
  void operatorPicksTheLook_ownerDraftsPreviewsAndPublishes() {
    Tenant tenant = newTenant();
    final String operatorName = TestData.fullName();
    ApiSession operator = signedInOperator(tenant, operatorName);
    String ownerEmail = newEmail();
    final String ownerName = saveUser(tenant, ownerEmail, Role.OWNER).getName();
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    ApiSession visitor = browser(tenant);
    String platform = "/api/v1/platform/tenants/%s/site-design".formatted(tenant.getId());

    Map<String, String> look =
        Map.of(
            "theme", "SMOKE",
            "header", "MINIMAL",
            "top", "STILL_PHOTO",
            "footer", "COLUMNS",
            "menu", "PRINTED_MENU");
    change(operator, HttpMethod.PUT, "%s/look".formatted(platform), look, 0)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.lastChange.name")
        .isEqualTo(operatorName);
    change(owner, HttpMethod.PUT, "%s/look".formatted(platform), look, 1)
        .expectStatus()
        .is4xxClientError();
    visits(visitor, PUBLIC, "$.look.theme", "SMOKE");
    visits(visitor, PUBLIC, "$.look.menu", "PRINTED_MENU");

    Map<String, Object> content =
        Map.of(
            "top",
            Map.of("heading", "Fresh momos"),
            "sections",
            List.of(Map.of("type", "STORY", "enabled", true, "text", "Since 1998")));
    change(owner, HttpMethod.PUT, "%s/draft".formatted(ADMIN), content, 1)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.unpublishedChanges")
        .isEqualTo(true)
        .jsonPath("$.lastChange.name")
        .isEqualTo(ownerName);
    visitor.get(PUBLIC).expectBody().jsonPath("$.content.top.heading").doesNotExist();

    String token =
        JsonMapper.shared()
            .readTree(
                owner
                    .post("%s/preview-links".formatted(ADMIN), null)
                    .expectStatus()
                    .isCreated()
                    .expectBody()
                    .returnResult()
                    .getResponseBody())
            .get("token")
            .asString();
    visits(
        visitor, "%s/previews/%s".formatted(PUBLIC, token), "$.content.top.heading", "Fresh momos");
    browser(newTenant()).get("%s/previews/%s".formatted(PUBLIC, token)).expectStatus().isNotFound();

    change(owner, HttpMethod.POST, "%s/publish".formatted(ADMIN), null, 2).expectStatus().isOk();
    visits(visitor, PUBLIC, "$.content.top.heading", "Fresh momos");

    Map<String, Object> order =
        Map.of(
            "sections",
            List.of(
                Map.of("type", "REVIEWS", "enabled", true),
                Map.of("from", 0, "type", "STORY", "enabled", true)));
    change(owner, HttpMethod.PUT, "%s/sections".formatted(platform), order, 3)
        .expectStatus()
        .is4xxClientError();
    visits(visitor, PUBLIC, "$.content.sections[0].type", "STORY");
    change(operator, HttpMethod.PUT, "%s/sections".formatted(platform), order, 3)
        .expectStatus()
        .isOk();
    visits(visitor, PUBLIC, "$.content.sections[0].type", "REVIEWS");
    visits(visitor, PUBLIC, "$.content.sections[1].text", "Since 1998");
  }

  private ApiSession signedInOperator(Tenant home, String name) {
    String email = newEmail();
    operators.saveAndFlush(
        new Operator(email, passwordEncoder.encode(PASSWORD), name, OperatorRole.ADMIN));
    ApiSession operator = browser(home);
    operator.signInAsOperator(email, PASSWORD);
    return operator;
  }

  private static ResponseSpec change(
      ApiSession session, HttpMethod method, String path, Map<String, ?> body, long version) {
    return session.send(
        method, path, body, headers -> headers.setIfMatch("\"%d\"".formatted(version)));
  }

  private static void visits(ApiSession visitor, String path, String field, String value) {
    visitor.get(path).expectStatus().isOk().expectBody().jsonPath(field).isEqualTo(value);
  }
}
