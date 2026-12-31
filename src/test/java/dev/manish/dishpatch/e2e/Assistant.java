package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Plays a chat assistant: from the refusal of its first call it finds out where to sign in, has an
 * owner or manager approve it, and then calls tools as the protocol's version of 2026-07-28 says.
 */
final class Assistant {

  static final String VERSION = "2026-07-28";
  static final String ENDPOINT = "/mcp";

  private static final String META = "io.modelcontextprotocol/";
  private static final String RETURN_TO = "https://assistant.e2e.test/callback";

  private final RestTestClient client;
  private final String clientId;
  private JsonNode server;
  private JsonNode resource;
  private String accessToken;
  private String refreshToken;

  private Assistant(RestTestClient client, String clientId) {
    this.client = client;
    this.clientId = clientId;
  }

  /**
   * Turns programs on for the restaurant.
   *
   * @param owner a signed-in owner
   */
  static void allow(ApiSession owner) {
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/program-access-settings",
            Map.of("allowed", true),
            headers -> {})
        .expectStatus()
        .isOk();
  }

  /**
   * Connects a new assistant, reading every address from what the server says.
   *
   * @param client the HTTP client
   * @param person the signed-in owner or manager who approves it
   * @return the assistant, with its first tokens
   */
  static Assistant connect(RestTestClient client, ApiSession person) {
    String challenge =
        new Assistant(client, null)
            .send("tools/list", Map.of())
            .expectStatus()
            .isUnauthorized()
            .returnResult(String.class)
            .getResponseHeaders()
            .getFirst(HttpHeaders.WWW_AUTHENTICATE);
    assertThat(challenge).startsWith("Bearer resource_metadata=\"");
    JsonNode resource = read(client, challenge.split("\"")[1]);
    JsonNode server =
        read(
            client,
            resource.path("authorization_servers").path(0).asString()
                + "/.well-known/oauth-authorization-server");
    String clientId =
        body(
                client
                    .post()
                    .uri(path(server.path("registration_endpoint")))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("client_name", "Assistant", "redirect_uris", List.of(RETURN_TO)))
                    .exchange(),
                201)
            .path("client_id")
            .asString();
    Assistant assistant = new Assistant(client, clientId);
    assistant.server = server;
    assistant.resource = resource;
    assistant.signIn(person);
    return assistant;
  }

  /**
   * An assistant that calls with a token it wasn't given for this.
   *
   * @param client the HTTP client
   * @param token the token
   * @return the assistant
   */
  static Assistant withToken(RestTestClient client, String token) {
    Assistant assistant = new Assistant(client, "none");
    assistant.accessToken = token;
    return assistant;
  }

  /**
   * Has a person approve the assistant, also once more, and keeps the new tokens.
   *
   * @param person the signed-in owner or manager who approves it
   */
  void signIn(ApiSession person) {
    String verifier = OpaqueTokens.generate();
    String query =
        """
        response_type=code&code_challenge_method=S256\
        &client_id=%s&redirect_uri=%s&scope=%s&resource=%s&code_challenge=%s\
        """
            .formatted(
                clientId,
                encoded(RETURN_TO),
                encoded(resource.path("scopes_supported").path(0).asString()),
                encoded(resource.path("resource").asString()),
                challenge(verifier));
    client
        .get()
        .uri(builder ->
            URI.create(
                "%s?%s"
                    .formatted(
                        builder.path(path(server.path("authorization_endpoint"))).build(), query)))
        .exchange()
        .expectStatus()
        .isFound();
    String back =
        body(person.post("/api/v1/admin/program-requests/approval", Map.of("query", query)), 200)
            .path("redirectTo")
            .asString();
    String code =
        UriUtils.decode(
            UriComponentsBuilder.fromUriString(back).build().getQueryParams().getFirst("code"),
            StandardCharsets.UTF_8);
    keep(
        token(
            Map.of(
                "grant_type",
                "authorization_code",
                "client_id",
                clientId,
                "code",
                code,
                "redirect_uri",
                RETURN_TO,
                "code_verifier",
                verifier)));
  }

  /** Exchanges the refresh token. */
  void refresh() {
    keep(refreshAttempt());
  }

  ResponseSpec refreshAttempt() {
    return token(
        Map.of(
            "grant_type", "refresh_token", "client_id", clientId, "refresh_token", refreshToken));
  }

  /** Gives the refresh token back, which ends what it was approved for. */
  void signOut() {
    post("/oauth2/revoke", Map.of("client_id", clientId, "token", refreshToken))
        .expectStatus()
        .isOk();
  }

  private void keep(ResponseSpec answer) {
    JsonNode tokens = body(answer, 200);
    accessToken = tokens.path("access_token").asString();
    refreshToken = tokens.path("refresh_token").asString();
  }

  private ResponseSpec token(Map<String, String> request) {
    return post("/oauth2/token", request);
  }

  private ResponseSpec post(String path, Map<String, String> request) {
    MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
    request.forEach(form::add);
    return client
        .post()
        .uri(path)
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .body(form)
        .exchange();
  }

  String accessToken() {
    return accessToken;
  }

  /**
   * Calls a tool that answers.
   *
   * @param tool the tool's name
   * @param arguments its arguments
   * @return the structured answer
   */
  JsonNode ask(String tool, Map<String, Object> arguments) {
    JsonNode result = call(tool, arguments);
    assertThat(result.path("isError").asBoolean()).as("%s", result).isFalse();
    return result.path("structuredContent");
  }

  /**
   * Calls a tool that refuses.
   *
   * @param tool the tool's name
   * @param arguments its arguments
   * @return what it says instead
   */
  String askInVain(String tool, Map<String, Object> arguments) {
    JsonNode result = call(tool, arguments);
    assertThat(result.path("isError").asBoolean()).as("%s", result).isTrue();
    assertThat(result.has("structuredContent")).isFalse();
    return result.path("content").path(0).path("text").asString();
  }

  /** Calls a tool, whatever it answers. */
  JsonNode call(String tool, Map<String, Object> arguments) {
    JsonNode answer = body(send("tools/call", Map.of("name", tool, "arguments", arguments)), 200);
    assertThat(answer.has("result")).as("%s", answer).isTrue();
    return answer.path("result");
  }

  /** The tools as the server describes them. */
  JsonNode tools() {
    return body(send("tools/list", Map.of()), 200).path("result").path("tools");
  }

  /**
   * Sends one request.
   *
   * @param method the protocol's method
   * @param parameters its parameters
   * @param more more headers, as pairs of name and value
   * @return the response
   */
  ResponseSpec send(String method, Map<String, Object> parameters, String... more) {
    Map<String, Object> all = new HashMap<>(parameters);
    all.put(
        "_meta",
        Map.of(
            META + "protocolVersion",
            VERSION,
            META + "clientCapabilities",
            Map.of(),
            META + "clientInfo",
            Map.of("name", "e2e", "version", "1")));
    return client
        .post()
        .uri(ENDPOINT)
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
        .headers(headers -> {
          headers.set("MCP-Protocol-Version", VERSION);
          headers.set("Mcp-Method", method);
          if (parameters.get("name") instanceof String name) {
            headers.set("Mcp-Name", name);
          }
          if (accessToken != null) {
            headers.setBearerAuth(accessToken);
          }
          for (int i = 0; i < more.length; i += 2) {
            headers.set(more[i], more[i + 1]);
          }
        })
        .body(Map.of("jsonrpc", "2.0", "id", 1, "method", method, "params", all))
        .exchange();
  }

  /** Reads one of the server's descriptions, whose public address the test server doesn't have. */
  private static JsonNode read(RestTestClient client, String address) {
    return body(client.get().uri(URI.create(address).getPath()).exchange(), 200);
  }

  private static String path(JsonNode address) {
    return URI.create(address.asString()).getPath();
  }

  private static String encoded(String value) {
    return UriUtils.encode(value, StandardCharsets.UTF_8);
  }

  private static String challenge(String verifier) {
    try {
      return Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(
              MessageDigest.getInstance("SHA-256")
                  .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static JsonNode body(ResponseSpec response, int status) {
    return JsonMapper.shared()
        .readTree(
            response
                .expectStatus()
                .isEqualTo(status)
                .expectBody()
                .returnResult()
                .getResponseBody());
  }
}
