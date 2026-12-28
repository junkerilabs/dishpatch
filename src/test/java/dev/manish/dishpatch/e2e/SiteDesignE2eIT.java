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
 * link and publishes it, an operator arranges its sections, adds an HTML block and keeps a custom
 * script, and the storefront follows each step (KAN-311, KAN-344, KAN-345, KAN-346, KAN-347).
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

    addAndRemoveHtmlBlock(operator, owner, visitor, platform);
    addAndRemoveScript(operator, owner, visitor, "%s/scripts".formatted(platform));
  }

  private static void addAndRemoveHtmlBlock(
      ApiSession operator, ApiSession owner, ApiSession visitor, String platform) {
    String blocks = "%s/html-blocks".formatted(platform);
    Map<String, Object> block =
        Map.of("name", "News", "width", "PAGE_COLUMN", "html", "<p>Hello</p><script>x()</script>");
    change(owner, HttpMethod.POST, blocks, block, 4).expectStatus().is4xxClientError();
    String blockId =
        JsonMapper.shared()
            .readTree(
                change(operator, HttpMethod.POST, blocks, block, 4)
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .returnResult()
                    .getResponseBody())
            .get("htmlBlocks")
            .get(0)
            .get("id")
            .asString();
    Map<String, Object> order =
        Map.of(
            "sections",
            List.of(
                Map.of("from", 2, "type", "HTML_BLOCK", "enabled", true),
                Map.of("from", 0, "type", "REVIEWS", "enabled", true),
                Map.of("from", 1, "type", "STORY", "enabled", true)));
    change(operator, HttpMethod.PUT, "%s/sections".formatted(platform), order, 5)
        .expectStatus()
        .isOk();
    visits(visitor, PUBLIC, "$.content.sections[0].blockId", blockId);
    visits(visitor, PUBLIC, "$.htmlBlocks[0].html", "<p>Hello</p>");

    String path = "%s/%s".formatted(blocks, blockId);
    change(
            operator,
            HttpMethod.PUT,
            path,
            Map.of("name", "News", "width", "PAGE_COLUMN", "html", "<p>Hello again</p>"),
            6)
        .expectStatus()
        .isOk();
    visits(visitor, PUBLIC, "$.htmlBlocks[0].html", "<p>Hello again</p>");
    change(operator, HttpMethod.DELETE, path, null, 7).expectStatus().isNoContent();
    visits(visitor, PUBLIC, "$.content.sections[0].type", "REVIEWS");
  }

  private static void addAndRemoveScript(
      ApiSession operator, ApiSession owner, ApiSession visitor, String scripts) {
    Map<String, Object> script =
        Map.of(
            "name",
            "Meta Pixel",
            "purpose",
            "Counts visits from our ads",
            "code",
            "<script src='https://pixel.example.com/p.js'></script>",
            "placement",
            "HEAD",
            "pages",
            List.of("HOME"),
            "enabled",
            true,
            "reason",
            "The owner asked for it");
    change(owner, HttpMethod.POST, scripts, script, 8).expectStatus().is4xxClientError();
    owner.get(scripts).expectStatus().is4xxClientError();
    String scriptId =
        JsonMapper.shared()
            .readTree(
                change(operator, HttpMethod.POST, scripts, script, 8)
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .jsonPath("$.scripts[0].changedBy")
                    .isNotEmpty()
                    .jsonPath("$.scripts[0].sources[0]")
                    .isEqualTo("https://pixel.example.com")
                    .returnResult()
                    .getResponseBody())
            .get("scripts")
            .get(0)
            .get("id")
            .asString();
    String onHomePage = "%s/scripts?page=HOME".formatted(PUBLIC);
    visits(visitor, onHomePage, "$[0].id", scriptId);
    visitor.get("%s/order-scripts".formatted(PUBLIC)).expectBody().jsonPath("$").isEmpty();
    owner
        .get("%s/scripts".formatted(ADMIN))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].name")
        .isEqualTo("Meta Pixel")
        .jsonPath("$[0].code")
        .doesNotExist();
    visitor.get("%s/scripts".formatted(ADMIN)).expectStatus().isUnauthorized();

    String path = "%s/%s".formatted(scripts, scriptId);
    change(operator, HttpMethod.POST, "%s/disable".formatted(path), null, 9)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.scripts[0].enabled")
        .isEqualTo(false);
    visitor.get(onHomePage).expectBody().jsonPath("$").isEmpty();
    change(operator, HttpMethod.DELETE, path, null, 10).expectStatus().isNoContent();
    operator.get(scripts).expectBody().jsonPath("$.scripts").isEmpty();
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
