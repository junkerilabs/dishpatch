package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/**
 * A chat assistant finds the server, is let in and asks about the restaurant over real HTTP
 * (KAN-396): with only its own token, and only about the restaurant that token names.
 */
class McpE2eIT extends ApiE2eTest {

  private static final String GET_RESTAURANT = "dishpatch_get_restaurant";

  @Autowired private DataSource dataSource;
  @LocalServerPort private int port;

  private JdbcClient jdbc;
  private Tenant tenant;
  private ApiSession owner;
  private UUID downtown;

  @BeforeEach
  void restaurantWithTwoLocations() {
    jdbc = JdbcClient.create(dataSource);
    tenant = newTenant();
    owner = signedIn(tenant, Role.OWNER);
    Assistant.allow(owner);
    downtown = TestLocations.insert(jdbc, tenant.getId());
    UUID airport = TestLocations.insert(jdbc, tenant.getId());
    jdbc.sql("update locations set name = 'Airport' where id = ?").param(airport).update();
  }

  @Test
  void ownersAssistant_findsTheServer_isLetIn_andReadsTheRestaurant() {
    Assistant assistant = Assistant.connect(client, owner);

    assertThat(assistant.tools().values())
        .extracting(tool -> tool.path("name").asString())
        .contains(GET_RESTAURANT);
    JsonNode restaurant = assistant.ask(GET_RESTAURANT, Map.of());

    assertThat(restaurant.path("name").asString()).isEqualTo(tenant.getName());
    assertThat(restaurant.path("covers").asString()).isEqualTo("every location");
    assertThat(names(restaurant)).containsExactly("Airport", "Downtown");
    assertThat(restaurant.path("locations").path(0).path("timeZone").asString())
        .isEqualTo("America/Chicago");
  }

  @Test
  void managersAssistant_seesOnlyTheirLocations() {
    String email = newEmail();
    UUID managerId = saveUser(tenant, email, Role.MANAGER).getId();
    TestStaff.assign(jdbc, tenant.getId(), managerId, downtown);
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);

    JsonNode restaurant = Assistant.connect(client, manager).ask(GET_RESTAURANT, Map.of());

    assertThat(names(restaurant)).containsExactly("Downtown");
  }

  /** An assistant that opens with a handshake, played by the protocol's own Java client. */
  @Test
  void assistantOfTheEarlierProtocol_getsTheSameTools() {
    Assistant assistant = Assistant.connect(client, owner);
    HttpClientStreamableHttpTransport transport =
        HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
            .endpoint(Assistant.ENDPOINT)
            .addHttpRequestCustomizer((request, method, uri, body, context) ->
                request.setHeader(HttpHeaders.AUTHORIZATION, "Bearer " + assistant.accessToken()))
            .build();
    try (McpSyncClient earlier = McpClient.sync(transport).build()) {
      assertThat(earlier.initialize().protocolVersion()).isEqualTo("2025-11-25");
      List<Tool> tools = earlier.listTools().tools();
      assertThat(tools)
          .extracting(Tool::name)
          .containsExactlyInAnyOrderElementsOf(
              assistant.tools().values().stream()
                  .map(tool -> tool.path("name").asString())
                  .toList());
      assertThat(tools).allMatch(tool -> tool.annotations().readOnlyHint());

      CallToolResult answer =
          earlier.callTool(CallToolRequest.builder(GET_RESTAURANT).arguments(Map.of()).build());

      assertThat(answer.isError()).isNotEqualTo(Boolean.TRUE);
      assertThat(answer.structuredContent())
          .asInstanceOf(InstanceOfAssertFactories.MAP)
          .containsEntry("name", tenant.getName());
    }
  }

  @Test
  void everyoneElsesToken_isRefused() {
    Tenant other = newTenant();
    Stream.of(
            owner.accessToken(),
            signedIn(tenant, Role.MANAGER).accessToken(),
            signedIn(tenant, Role.STAFF).accessToken(),
            signedIn(tenant, Role.CUSTOMER).accessToken(),
            signedIn(other, Role.OWNER).accessToken(),
            inside(tenant, OperatorRole.ADMIN).accessToken(),
            "not-a-token")
        .forEach(token ->
            assertThat(challenge(token))
                .as(token)
                .contains("error=\"invalid_token\"")
                .contains("/.well-known/oauth-protected-resource/mcp\""));
  }

  private String challenge(String token) {
    return client
        .post()
        .uri(Assistant.ENDPOINT)
        .headers(headers -> headers.setBearerAuth(token))
        .exchange()
        .expectStatus()
        .isUnauthorized()
        .returnResult(String.class)
        .getResponseHeaders()
        .getFirst(HttpHeaders.WWW_AUTHENTICATE);
  }

  @Test
  void tokenAndHeadersOfTwoRestaurants_readTheTokens() {
    Tenant other = newTenant();
    Assistant assistant = Assistant.connect(client, owner);

    JsonNode answer =
        Assistant.body(
                assistant.send(
                    "tools/call",
                    Map.of("name", GET_RESTAURANT, "arguments", Map.of()),
                    "X-Tenant",
                    other.getSlug()),
                200)
            .path("result");

    assertThat(answer.path("structuredContent").path("name").asString())
        .isEqualTo(tenant.getName());
  }

  @Test
  void description_namesOnlyThisServer_whateverHostIsAsked() {
    for (String path :
        List.of(
            "/.well-known/oauth-protected-resource", "/.well-known/oauth-protected-resource/mcp")) {
      client
          .get()
          .uri(path)
          .header("X-Forwarded-Host", "evil.example")
          .exchange()
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.resource")
          .isEqualTo("https://api.test.invalid/mcp")
          .jsonPath("$.authorization_servers.length()")
          .isEqualTo(1)
          .jsonPath("$.authorization_servers[0]")
          .isEqualTo("https://api.test.invalid")
          .jsonPath("$.scopes_supported[0]")
          .isEqualTo("restaurant:read")
          .jsonPath("$.tls_client_certificate_bound_access_tokens")
          .isEqualTo(false);
    }
  }

  @Test
  void pageInBrowser_isRefusedInBothVersions() {
    Assistant assistant = Assistant.connect(client, owner);

    assistant
        .send("tools/list", Map.of(), "Origin", "https://evil.example")
        .expectStatus()
        .isForbidden();
    assistant
        .send(
            "tools/list",
            Map.of(),
            "Origin",
            "https://evil.example",
            "MCP-Protocol-Version",
            "2025-11-25")
        .expectStatus()
        .isForbidden();
  }

  /** What ends an assistant's refresh token ends its next call too, not a quarter hour later. */
  @ParameterizedTest
  @ValueSource(strings = {"disconnected", "switched off", "disabled", "demoted", "suspended"})
  void accessThatEnded_stopsTheNextCall(String how) {
    String email = newEmail();
    UUID managerId = saveUser(tenant, email, Role.MANAGER).getId();
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);
    Assistant assistant = Assistant.connect(client, manager);
    assistant.ask(GET_RESTAURANT, Map.of());

    switch (how) {
      case "disconnected" -> disconnect();
      case "switched off" ->
          jdbc.sql("update staff_sign_in_settings set programs_allowed = false where tenant_id = ?")
              .param(tenant.getId())
              .update();
      case "disabled" ->
          jdbc.sql("update users set status = 'DISABLED' where id = ?").param(managerId).update();
      case "demoted" ->
          jdbc.sql("update user_roles set role = 'STAFF' where user_id = ?")
              .param(managerId)
              .update();
      default ->
          jdbc.sql("update tenants set status = 'SUSPENDED' where id = ?")
              .param(tenant.getId())
              .update();
    }

    assistant.send("tools/list", Map.of()).expectStatus().isUnauthorized();
    assistant.refreshAttempt().expectStatus().isBadRequest();
  }

  @Test
  void token_isGoodForItsOwnApprovalOnly() {
    Assistant assistant = Assistant.connect(client, owner);
    final Assistant first = Assistant.withToken(client, assistant.accessToken());
    disconnect();

    assistant.signIn(owner);

    final Assistant second = Assistant.withToken(client, assistant.accessToken());
    first.send("tools/list", Map.of()).expectStatus().isUnauthorized();
    second.ask(GET_RESTAURANT, Map.of());

    assistant.signIn(owner);
    second.ask(GET_RESTAURANT, Map.of());
    final Assistant third = Assistant.withToken(client, assistant.accessToken());
    assistant.refresh();
    third.ask(GET_RESTAURANT, Map.of());
    assistant.signOut();

    third.send("tools/list", Map.of()).expectStatus().isUnauthorized();
    assistant.send("tools/list", Map.of()).expectStatus().isUnauthorized();
    second.ask(GET_RESTAURANT, Map.of());
  }

  /** Takes back the one connection the restaurant has. */
  private void disconnect() {
    String connection =
        Assistant.body(owner.get("/api/v1/admin/program-connections"), 200)
            .path("content")
            .path(0)
            .path("id")
            .asString();
    owner
        .send(
            HttpMethod.DELETE,
            "/api/v1/admin/program-connections/" + connection,
            null,
            headers -> {})
        .expectStatus()
        .isNoContent();
  }

  private ApiSession signedIn(Tenant restaurant, Role role) {
    String email = newEmail();
    saveUser(restaurant, email, role);
    ApiSession session = browser(restaurant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static List<String> names(JsonNode restaurant) {
    return restaurant.path("locations").values().stream()
        .map(location -> location.path("name").asString())
        .toList();
  }
}
