package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.support.TestData;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.text.ParseException;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * An outside program registers, a restaurant's owner lets it in, and it gets tokens over real HTTP
 * (KAN-372): what those tokens open, and every way its access ends.
 */
class ProgramAccessE2eIT extends ApiE2eTest {

  private static final String ISSUER = "https://api.test.invalid";
  private static final String RESOURCE = ISSUER + "/mcp";
  private static final String RETURN_TO = "https://assistant.e2e.test/callback";
  private static final String STATE = "what the program wants back & more";
  private static final String CONNECTIONS = "/api/v1/admin/program-connections";
  private static final String SETTINGS = "/api/v1/admin/program-access-settings";

  @Autowired private DataSource dataSource;

  private Tenant tenant;
  private String email;
  private UUID managerId;
  private ApiSession manager;
  private ApiSession owner;
  private String clientId;
  private final String verifier = OpaqueTokens.generate();

  @BeforeEach
  void restaurantThatAllowsPrograms() {
    tenant = newTenant();
    email = newEmail();
    managerId = saveUser(tenant, email, Role.MANAGER).getId();
    manager = signedIn(tenant, email);
    owner = signedIn(tenant, savedOwner());
    allow(owner, true).expectStatus().isOk();
    clientId = register("Assistant", RETURN_TO);
  }

  private String savedOwner() {
    String address = newEmail();
    saveUser(tenant, address, Role.OWNER);
    return address;
  }

  @Test
  void approvedProgram_getsTokensForItsResource_andNothingElse() throws ParseException {
    String query = query(Map.of());
    ResponseSpec sent = authorize(query);
    sent.expectStatus().isFound();
    assertThat(location(sent)).hasToString(APPROVAL_PAGE + "?" + query);
    manager
        .post("/api/v1/admin/program-requests/review", Map.of("query", "?" + query))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.programName")
        .isEqualTo("Assistant")
        .jsonPath("$.returnsTo")
        .isEqualTo("assistant.e2e.test")
        .jsonPath("$.permissions[0].scope")
        .isEqualTo("restaurant:read")
        .jsonPath("$.permissions[0].description")
        .isNotEmpty();

    URI back = approve(manager, query);

    assertThat(back.toString()).startsWith(RETURN_TO + "?code=");
    Map<String, String> answer = answer(back);
    assertThat(answer).containsEntry("state", STATE).containsEntry("iss", ISSUER);
    ResponseSpec exchanged = exchange(answer.get("code"));
    exchanged.expectHeader().valueMatches(HttpHeaders.CACHE_CONTROL, ".*no-store.*");
    JsonNode tokens = body(exchanged, 200);
    assertThat(tokens.path("token_type").asString()).isEqualTo("Bearer");
    assertThat(tokens.path("scope").asString()).isEqualTo("restaurant:read");
    String accessToken = tokens.path("access_token").asString();
    JWTClaimsSet claims = SignedJWT.parse(accessToken).getJWTClaimsSet();
    assertThat(claims.getIssuer()).isEqualTo(ISSUER);
    assertThat(claims.getAudience()).containsExactly(RESOURCE);
    assertThat(claims.getSubject()).isEqualTo(managerId.toString());
    assertThat(claims.getStringClaim("tenant")).isEqualTo(tenant.getId().toString());
    assertThat(claims.getStringClaim("client_id")).isEqualTo(clientId);
    assertThat(claims.getStringClaim("sid"))
        .isEqualTo(
            JdbcClient.create(dataSource)
                .sql("select id from program_sessions where tenant_id = ?")
                .param(tenant.getId())
                .query(String.class)
                .single());
    assertThat(claims.getStringClaim("scope")).isEqualTo("restaurant:read");
    assertThat(claims.getClaims()).doesNotContainKey("roles");
    assertThat(
            Duration.between(
                claims.getIssueTime().toInstant(), claims.getExpirationTime().toInstant()))
        .isEqualTo(Duration.ofMinutes(15));

    for (String path :
        List.of("/api/v1/me", "/api/v1/admin/users", CONNECTIONS, "/api/v1/locations")) {
      client
          .get()
          .uri(path)
          .header("X-Tenant", tenant.getSlug())
          .headers(headers -> headers.setBearerAuth(accessToken))
          .exchange()
          .expectStatus()
          .isUnauthorized();
    }
  }

  @Test
  void refreshToken_isExchangedOnce_andTheOneBeforeMayBeTheProgramsSecondTry() {
    JsonNode first = connect(manager);
    JsonNode second = body(refresh(first), 200);
    assertThat(second.path("refresh_token").asString())
        .isNotEqualTo(first.path("refresh_token").asString());

    refuse(refresh(first), "invalid_grant");
    JsonNode third = body(refresh(second), 200);

    updateSessions("refreshed_at = refreshed_at - interval '1 minute'");
    refuse(refresh(second), "invalid_grant");
    refuse(refresh(third), "invalid_grant");
    assertThat(connections(owner)).isEmpty();
    assertThat(audited("PROGRAM_TOKEN_REUSED")).isEqualTo(1);
  }

  /** However often a thief refreshes, the real program's next try ends what the thief holds. */
  @Test
  void olderRefreshToken_endsTheSession_evenRightAfterRefresh() {
    JsonNode first = connect(manager);
    JsonNode thiefs = body(refresh(body(refresh(first), 200)), 200);

    refuse(refresh(first), "invalid_grant");

    refuse(refresh(thiefs), "invalid_grant");
    assertThat(audited("PROGRAM_TOKEN_REUSED")).isEqualTo(1);
  }

  /** Whoever sees a used code learns which session it was, and nothing that harms it. */
  @Test
  void madeUpToken_endsNothing() {
    String code = answer(approve(manager, query(Map.of()))).get("code");
    JsonNode tokens = body(exchange(code), 200);
    updateSessions("refreshed_at = refreshed_at - interval '1 minute'");
    String session = code.substring(0, code.lastIndexOf('.'));

    for (String madeUp :
        List.of(
            code,
            "%s.%s".formatted(session, OpaqueTokens.generate()),
            "%s.%s.%s".formatted(session, OpaqueTokens.generate(), OpaqueTokens.generate()),
            "not a token",
            session)) {
      refuse(
          token(
              Map.of(
                  "grant_type", "refresh_token", "client_id", clientId, "refresh_token", madeUp)),
          "invalid_grant");
    }

    body(refresh(tokens), 200);
  }

  @Test
  void session_endsAfterNinetyDays_howeverMuchItIsUsed() {
    JsonNode tokens = connect(manager);
    updateSessions("created_at = now() - interval '80 days'");

    body(refresh(tokens), 200);

    assertThat(
            JdbcClient.create(dataSource)
                .sql(
                    """
                    select expires_at = created_at + interval '90 days' from program_sessions
                     where tenant_id = ?
                    """)
                .param(tenant.getId())
                .query(Boolean.class)
                .single())
        .isTrue();
  }

  /** So a program in daily use is still known when the person connects it again. */
  @Test
  void refreshing_keepsTheProgramRegistered() {
    JsonNode tokens = connect(manager);
    JdbcClient jdbc = JdbcClient.create(dataSource);
    jdbc.sql(
            "update outside_programs set last_used_at = now() - interval '29 days' where client_id"
                + " = ?")
        .param(clientId)
        .update();

    body(refresh(tokens), 200);

    assertThat(
            jdbc.sql(
                    "select last_used_at > now() - interval '1 hour' from outside_programs where"
                        + " client_id = ?")
                .param(clientId)
                .query(Boolean.class)
                .single())
        .isTrue();
  }

  /**
   * Someone who holds a stolen access token must not turn it into a program's lasting access while
   * the person is changing their password.
   */
  @Test
  void approval_duringPasswordChange_isRefusedAfterIt() throws Exception {
    CompletableFuture<ResponseSpec> approval;
    try (Connection change = dataSource.getConnection()) {
      change.setAutoCommit(false);
      run(change, "update users set token_version = token_version + 1 where id = ?", managerId);
      approval = CompletableFuture.supplyAsync(() -> request(manager, "approval", query(Map.of())));
      awaitSomeoneWaiting();
      change.commit();
    }

    approval
        .join()
        .expectStatus()
        .isUnauthorized()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("ACCESS_TOKEN_OUTDATED");
    assertThat(connections(owner)).isEmpty();
  }

  /** Neither fails: the two lock the same rows in the same order. */
  @Test
  void disconnecting_whileTheProgramRefreshes_wins() throws Exception {
    JsonNode tokens = connect(manager);
    UUID connection = UUID.fromString(connections(manager).get(0).path("id").asString());
    CompletableFuture<ResponseSpec> refresh;
    try (Connection disconnect = dataSource.getConnection()) {
      disconnect.setAutoCommit(false);
      run(disconnect, "select id from program_connections where id = ? for update", connection);
      refresh = CompletableFuture.supplyAsync(() -> refresh(tokens));
      awaitSomeoneWaiting();
      run(disconnect, "delete from program_connections where id = ?", connection);
      disconnect.commit();
    }

    refuse(refresh.join(), "invalid_grant");
  }

  private static void run(Connection connection, String sql, UUID id) throws SQLException {
    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setObject(1, id);
      statement.execute();
    }
  }

  private void awaitSomeoneWaiting() {
    await()
        .atMost(Duration.ofSeconds(20))
        .until(() ->
            JdbcClient.create(dataSource)
                    .sql("select count(*) from pg_locks where not granted")
                    .query(Long.class)
                    .single()
                > 0);
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api/v1/auth/password/change", "/api/v1/auth/logout-all"})
  void newPassword_orSigningOutEverywhere_endsThePersonsPrograms(String path) {
    JsonNode tokens = connect(manager);

    manager
        .post(
            path,
            path.endsWith("change")
                ? Map.of("currentPassword", PASSWORD, "newPassword", TestData.password())
                : null)
        .expectStatus()
        .is2xxSuccessful();

    refuse(refresh(tokens), "invalid_grant");
    assertThat(connections(owner)).isEmpty();
  }

  @Test
  void givingBack_worksWhileTheRestaurantIsSuspended() {
    JsonNode tokens = connect(manager);
    setTenantStatus("SUSPENDED");
    form("/oauth2/revoke", revocation(tokens)).expectStatus().isOk();
    setTenantStatus("ACTIVE");

    refuse(refresh(tokens), "invalid_grant");
  }

  @Test
  void givingBack_isForTheProgramsOwnToken() {
    JsonNode tokens = connect(manager);
    String otherProgram = register("Other", RETURN_TO);

    form(
            "/oauth2/revoke",
            Map.of("client_id", otherProgram, "token", tokens.path("refresh_token").asString()))
        .expectStatus()
        .is4xxClientError();
    form("/oauth2/revoke", Map.of("token", tokens.path("refresh_token").asString()))
        .expectStatus()
        .isUnauthorized();

    body(refresh(tokens), 200);
  }

  private void setTenantStatus(String status) {
    JdbcClient.create(dataSource)
        .sql("update tenants set status = ? where id = ?")
        .params(status, tenant.getId())
        .update();
  }

  @Test
  void twoRefreshes_atTheSameMoment_giveOneNewToken() {
    JsonNode tokens = connect(manager);

    List<Integer> statuses =
        IntStream.range(0, 8)
            .mapToObj(i ->
                CompletableFuture.supplyAsync(
                    () -> refresh(tokens).returnResult(String.class).getStatus().value()))
            .toList()
            .stream()
            .map(CompletableFuture::join)
            .toList();

    assertThat(statuses).containsOnly(200, 400).containsOnlyOnce(200);
  }

  @Test
  void codeUsedTwice_takesTheFirstTokensBack() {
    String code = answer(approve(manager, query(Map.of()))).get("code");
    JsonNode tokens = body(exchange(code), 200);

    refuse(exchange(code), "invalid_grant");

    refuse(refresh(tokens), "invalid_grant");
  }

  @Test
  void code_worksOnlyForTheProgramThatAsked_asItAsked() {
    String code = answer(approve(manager, query(Map.of()))).get("code");

    refuse(exchange(code, Map.of("code_verifier", OpaqueTokens.generate())), "invalid_grant");
    refuse(exchange(code, Map.of("redirect_uri", RETURN_TO + "/other")), "invalid_grant");
    refuse(exchange(code, Map.of("resource", "https://elsewhere.e2e.test")), "invalid_target");
    body(exchange(code, Map.of("resource", RESOURCE)), 200);

    String another = answer(approve(manager, query(Map.of()))).get("code");
    String otherProgram = register("Other", RETURN_TO);
    refuse(exchange(another, Map.of("client_id", otherProgram)), "invalid_grant");
    // Whoever holds a code that isn't theirs stole it, so it is no good to anyone any more.
    refuse(exchange(another), "invalid_grant");
  }

  /** Saying it in two places must not get a stolen code past the proof that goes with it. */
  @Test
  void code_needsItsProof_whateverElseTheRequestSays() {
    String code = answer(approve(manager, query(Map.of()))).get("code");
    Map<String, String> withoutProof =
        Map.of(
            "grant_type",
            "authorization_code",
            "client_id",
            clientId,
            "code",
            code,
            "redirect_uri",
            RETURN_TO);

    token(withoutProof).expectStatus().isUnauthorized();
    form("/oauth2/token?grant_type=refresh_token", withoutProof)
        .expectStatus()
        .is4xxClientError()
        .expectBody()
        .jsonPath("$.access_token")
        .doesNotExist();
    body(exchange(code), 200);
  }

  @Test
  void code_expires() {
    String code = answer(approve(manager, query(Map.of()))).get("code");
    updateSessions("expires_at = now() - interval '1 second'");

    refuse(exchange(code), "invalid_grant");
  }

  @Test
  void refreshToken_worksOnlyForItsProgram() {
    JsonNode tokens = connect(manager);
    String otherProgram = register("Other", RETURN_TO);

    refuse(
        token(
            Map.of(
                "grant_type",
                "refresh_token",
                "client_id",
                otherProgram,
                "refresh_token",
                tokens.path("refresh_token").asString())),
        "invalid_grant");
    body(refresh(tokens), 200);
  }

  @Test
  void disconnecting_stopsTheRefreshTokenAtOnce() {
    final JsonNode managers = connect(manager);
    final JsonNode owners = connect(owner);
    JsonNode own = connections(manager).get(0);
    assertThat(connections(manager)).hasSize(1);
    assertThat(own.path("programName").asString()).isEqualTo("Assistant");
    assertThat(own.path("userId").asString()).isEqualTo(managerId.toString());
    assertThat(own.path("lastUsedAt").asString()).isNotEmpty();
    List<JsonNode> all = connections(owner);
    assertThat(all).hasSize(2);
    String ownersConnection = all.get(0).path("id").asString();

    disconnect(manager, ownersConnection).expectStatus().isNotFound();
    disconnect(owner, own.path("id").asString()).expectStatus().isNoContent();

    refuse(refresh(managers), "invalid_grant");
    disconnect(owner, own.path("id").asString()).expectStatus().isNotFound();
    assertThat(connections(manager)).isEmpty();
    body(refresh(owners), 200);
    assertThat(audited("PROGRAM_CONNECTED")).isEqualTo(2);
    assertThat(audited("PROGRAM_DISCONNECTED")).isEqualTo(1);
  }

  @Test
  void otherRestaurant_neitherSeesNorEndsTheConnection() {
    final JsonNode tokens = connect(manager);
    String connection = connections(manager).get(0).path("id").asString();
    Tenant other = newTenant();
    String address = newEmail();
    saveUser(other, address, Role.OWNER);
    ApiSession stranger = signedIn(other, address);

    assertThat(connections(stranger)).isEmpty();
    disconnect(stranger, connection).expectStatus().isNotFound();
    allow(stranger, true).expectStatus().isOk();
    allow(stranger, false).expectStatus().isOk();

    body(refresh(tokens), 200);
  }

  @Test
  void approvingAgain_keepsOneConnection_forTwoComputers() {
    JsonNode laptop = connect(manager);
    final JsonNode phone = connect(manager);

    assertThat(connections(manager)).hasSize(1);
    form("/oauth2/revoke", revocation(laptop)).expectStatus().isOk();

    refuse(refresh(laptop), "invalid_grant");
    JsonNode next = body(refresh(phone), 200);
    form("/oauth2/revoke", revocation(next)).expectStatus().isOk();
    assertThat(connections(manager)).isEmpty();
    // Revoking what is gone already is no error (RFC 7009).
    form("/oauth2/revoke", revocation(next)).expectStatus().isOk();
  }

  @ParameterizedTest
  @CsvSource({"status,DISABLED", "role,STAFF"})
  void changedPerson_losesTheirPrograms(String what, String value) {
    JsonNode tokens = connect(manager);
    final JsonNode owners = connect(owner);

    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/users/%s/%s".formatted(managerId, what),
            Map.of(what, value),
            headers -> {})
        .expectStatus()
        .is2xxSuccessful();

    refuse(refresh(tokens), "invalid_grant");
    assertThat(connections(owner)).hasSize(1);
    body(refresh(owners), 200);
  }

  /** Even when the change reached the account without ending the connection. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "update users set status = 'DISABLED' where id = :person",
        "update user_roles set role = 'STAFF' where user_id = :person",
        "update staff_sign_in_settings set programs_allowed = false where tenant_id = :tenant",
        "update tenants set status = 'SUSPENDED' where id = :tenant"
      })
  void refresh_checksThePersonAndTheRestaurantAgain(String change) {
    JsonNode tokens = connect(manager);
    JdbcClient.create(dataSource)
        .sql(change)
        .params(Map.of("person", managerId, "tenant", tenant.getId()))
        .update();

    refuse(refresh(tokens), "invalid_grant");
  }

  @Test
  void turningItOff_endsEveryConnection_andTurningItOnBringsNoneBack() {
    final JsonNode tokens = connect(manager);
    final String waiting = answer(approve(manager, query(Map.of()))).get("code");
    allow(manager, false).expectStatus().isForbidden();

    allow(owner, false)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.allowed")
        .isEqualTo(false)
        .jsonPath("$.available")
        .isEqualTo(true);

    refuse(refresh(tokens), "invalid_grant");
    for (String step : List.of("review", "approval")) {
      request(manager, step, query(Map.of()))
          .expectStatus()
          .isEqualTo(409)
          .expectBody()
          .jsonPath("$.code")
          .isEqualTo("PROGRAM_ACCESS_OFF");
    }
    allow(owner, true).expectStatus().isOk();
    refuse(refresh(tokens), "invalid_grant");
    refuse(exchange(waiting), "invalid_grant");
    assertThat(connections(owner)).isEmpty();
  }

  @Test
  void refusing_tellsTheProgram() {
    ResponseSpec refused = request(manager, "refusal", query(Map.of()));

    URI back = URI.create(body(refused, 200).path("redirectTo").asString());

    assertThat(answer(back))
        .containsEntry("error", "access_denied")
        .containsEntry("state", STATE)
        .containsEntry("iss", ISSUER)
        .doesNotContainKey("code");
    assertThat(connections(owner)).isEmpty();
  }

  /** Nobody is sent to an address the program didn't register. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://assistant.e2e.test/callback/",
        "https://assistant.e2e.test/callback?next=1",
        "https://assistant.e2e.test:8443/callback",
        "http://assistant.e2e.test/callback",
        "https://evil.e2e.test/callback",
        "https://assistant.e2e.test/callback#x"
      })
  void redirectAddress_isMatchedExactly(String address) {
    String query = query(Map.of("redirect_uri", address));

    ResponseSpec sent = authorize(query);

    sent.expectStatus().isBadRequest().expectHeader().doesNotExist(HttpHeaders.LOCATION);
    for (String step : List.of("review", "approval", "refusal")) {
      refuseRequest(request(manager, step, query));
    }
  }

  static Stream<Map<String, String>> requestsThatAskWrongly() {
    return Stream.of(
        Map.of("code_challenge", ""),
        Map.of("code_challenge", "\0"),
        Map.of("code_challenge", "short"),
        Map.of("code_challenge_method", "plain"),
        Map.of("request_uri", "urn:example:1"),
        Map.of("redirect_uri", "http://127.0.0.1:99999999999/callback"),
        Map.of("redirect_uri", "https://assistant.e2e.test/callback?x[]=1"),
        Map.of("resource", "https://elsewhere.e2e.test/mcp"),
        Map.of("scope", "restaurant:read restaurant:write"),
        Map.of("scope", "openid"),
        Map.of("response_type", "token"),
        Map.of("client_id", "unknown"),
        Map.of("redirect_uri", ""));
  }

  @ParameterizedTest
  @MethodSource("requestsThatAskWrongly")
  void wrongRequest_reachesNoApproval(Map<String, String> change) {
    String query = query(change);

    ResponseSpec sent = authorize(query);

    URI address = location(sent);
    if (address == null) {
      sent.expectStatus().isBadRequest();
    } else {
      assertThat(address.toString()).startsWith(RETURN_TO + "?error=");
      assertThat(answer(address)).containsEntry("state", STATE).containsEntry("iss", ISSUER);
    }
    for (String step : List.of("review", "approval")) {
      refuseRequest(request(manager, step, query));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"?", "client_id", "x=%zz", "client_id=a&client_id=b", "client_id=%00"})
  void nonsense_isRefused(String query) {
    refuseRequest(request(manager, "review", query));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://localhost:51234/callback",
        "http://127.0.0.1:51234/callback",
        "http://[::1]:51234/callback"
      })
  void programOnThePersonsComputer_mayAnswerThere(String address) {
    clientId = register(null, address);
    String query = query(Map.of("redirect_uri", address));

    String code = answer(approve(manager, query)).get("code");

    body(exchange(code, Map.of("redirect_uri", address)), 200);
  }

  /** A program that listens on whichever port is free registers one and uses another. */
  @Test
  void programOnThePersonsComputer_mayListenOnAnotherPort() {
    clientId = register("Terminal", "http://127.0.0.1/callback");
    String address = "http://127.0.0.1:51234/callback";

    String code = answer(approve(manager, query(Map.of("redirect_uri", address)))).get("code");

    body(exchange(code, Map.of("redirect_uri", address)), 200);
  }

  /** The server reads a description into memory whole, so a large one is turned away first. */
  @ParameterizedTest
  @ValueSource(strings = {"/oauth2/register", "/oauth2/regi%73ter"})
  void largeDescription_isTurnedAway(String path) {
    client
        .post()
        .uri(builder -> URI.create(builder.build() + path))
        .contentType(MediaType.APPLICATION_JSON)
        .body(
            "{\"redirect_uris\": [\"%s\"], \"x\": \"%s\"}".formatted(RETURN_TO, "x".repeat(20_000)))
        .exchange()
        .expectStatus()
        .isEqualTo(413);
  }

  @Test
  void requestThatSaysSomethingTwice_reachesNoApproval() {
    for (String again : List.of("&scope=restaurant:read", "&%73cope=restaurant:read")) {
      String query = query(Map.of()) + again;
      authorize(query)
          .expectStatus()
          .isBadRequest()
          .expectHeader()
          .doesNotExist(HttpHeaders.LOCATION);
      refuseRequest(request(manager, "approval", query));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"/oauth2/token", "/oauth2/revoke"})
  void parameterSentTwice_isRefused(String path) {
    String code = answer(approve(manager, query(Map.of()))).get("code");
    form(
            path + "?code=" + code,
            Map.of(
                "grant_type",
                "authorization_code",
                "client_id",
                clientId,
                "token",
                code,
                "code",
                code,
                "redirect_uri",
                RETURN_TO,
                "code_verifier",
                verifier))
        .expectStatus()
        .isBadRequest();

    body(exchange(code), 200);
  }

  static Stream<Map<String, Object>> registrationsThatAreRefused() {
    return Stream.of(
        Map.of("client_name", "No address"),
        Map.of("redirect_uris", List.of()),
        Map.of("redirect_uris", List.of("http://assistant.e2e.test/callback")),
        Map.of("redirect_uris", List.of("javascript:alert(1)")),
        Map.of("redirect_uris", List.of("myapp://callback")),
        Map.of("redirect_uris", List.of(RETURN_TO + "#part")),
        Map.of("redirect_uris", List.of("https://user:secret@assistant.e2e.test/callback")),
        Map.of("redirect_uris", List.of("https:/callback")),
        Map.of("redirect_uris", List.of(RETURN_TO + "?x[]=1")),
        Map.of("redirect_uris", List.of(RETURN_TO + "/é")),
        Map.of("redirect_uris", List.of("http://127.0.0.1:99999999999/callback")),
        Map.of(
            "redirect_uris", List.of(RETURN_TO), "client_name", "safe%ctenalp".formatted(0x202E)),
        Map.of("redirect_uris", List.of(RETURN_TO + "/" + "x".repeat(500))),
        Map.of("redirect_uris", List.of(RETURN_TO), "client_name", "x".repeat(81)),
        Map.of("redirect_uris", List.of(RETURN_TO), "client_name", "two\nlines"));
  }

  @ParameterizedTest
  @MethodSource("registrationsThatAreRefused")
  void registration_isRefused(Map<String, Object> request) {
    registration(request).expectStatus().isBadRequest().expectBody().jsonPath("$.error").exists();
  }

  /** Whatever it asks for, it gets no secret and no more than the one permission. */
  @Test
  void registration_givesTheSameTermsToEveryProgram() {
    JsonNode registered =
        body(
            registration(
                Map.of(
                    "client_name", "Greedy",
                    "redirect_uris", List.of(RETURN_TO),
                    "token_endpoint_auth_method", "client_secret_basic",
                    "grant_types", List.of("client_credentials", "authorization_code"),
                    "scope", "restaurant:write everything")),
            201);

    assertThat(registered.has("client_secret")).isFalse();
    assertThat(registered.path("token_endpoint_auth_method").asString()).isEqualTo("none");
    assertThat(registered.path("grant_types").values().stream().map(JsonNode::asString))
        .containsExactlyInAnyOrder("authorization_code", "refresh_token");
    assertThat(registered.path("scope").asString()).isEqualTo("restaurant:read");
    String program = registered.path("client_id").asString();
    token(Map.of("grant_type", "client_credentials", "client_id", program))
        .expectStatus()
        .isUnauthorized();
  }

  @Test
  void description_saysOnlyWhatIsServed() {
    JsonNode description =
        body(client.get().uri("/.well-known/oauth-authorization-server").exchange(), 200);

    assertThat(description.propertyNames())
        .containsExactlyInAnyOrder(
            "issuer",
            "authorization_endpoint",
            "token_endpoint",
            "token_endpoint_auth_methods_supported",
            "jwks_uri",
            "response_types_supported",
            "grant_types_supported",
            "revocation_endpoint",
            "revocation_endpoint_auth_methods_supported",
            "registration_endpoint",
            "code_challenge_methods_supported",
            "scopes_supported",
            "authorization_response_iss_parameter_supported");
    assertThat(description.path("issuer").asString()).isEqualTo(ISSUER);
    assertThat(description.path("registration_endpoint").asString())
        .isEqualTo(ISSUER + "/oauth2/register");
    client.get().uri("/.well-known/jwks/staff").exchange().expectStatus().isOk();
  }

  @ParameterizedTest
  @CsvSource({
    "POST,/oauth2/introspect",
    "POST,/oauth2/par",
    "POST,/oauth2/device_authorization",
    "GET,/oauth2/jwks",
    "POST,/oauth2/authorize",
    "GET,/oauth2/token",
    "GET,/userinfo",
    "GET,/.well-known/openid-configuration",
    "POST,/connect/register"
  })
  void everythingElse_staysClosed(String method, String path) {
    client
        .method(HttpMethod.valueOf(method))
        .uri(path)
        .exchange()
        .expectStatus()
        .value(status -> assertThat(status).isIn(401, 403));
  }

  @Test
  void tellsOwnersAndManagersTheAddressToTypeIntoTheChatApp() {
    for (ApiSession person : List.of(owner, manager)) {
      assertThat(body(person.get(SETTINGS), 200).path("address").asString()).isEqualTo(RESOURCE);
    }
  }

  @Test
  void operatorInsideTheRestaurant_reachesNoneOfIt() {
    ApiSession operator = inside(tenant, OperatorRole.ADMIN);

    operator.get(CONNECTIONS).expectStatus().isForbidden();
    operator.get(SETTINGS).expectStatus().isForbidden();
    request(operator, "approval", query(Map.of())).expectStatus().isForbidden();
  }

  private ApiSession signedIn(Tenant restaurant, String address) {
    ApiSession session = browser(restaurant);
    session.signIn(address, PASSWORD);
    return session;
  }

  private JsonNode connect(ApiSession person) {
    return body(exchange(answer(approve(person, query(Map.of()))).get("code")), 200);
  }

  private String register(String name, String address) {
    Map<String, Object> request =
        name == null
            ? Map.of("redirect_uris", List.of(address))
            : Map.of("client_name", name, "redirect_uris", List.of(address));
    return body(registration(request), 201).path("client_id").asString();
  }

  private ResponseSpec registration(Map<String, Object> request) {
    return client
        .post()
        .uri("/oauth2/register")
        .contentType(MediaType.APPLICATION_JSON)
        .body(request)
        .exchange();
  }

  /** The program's request, with some parts changed, or left out when empty. */
  private String query(Map<String, String> change) {
    Map<String, String> parts =
        new TreeMap<>(
            Map.of(
                "response_type",
                "code",
                "client_id",
                clientId,
                "redirect_uri",
                RETURN_TO,
                "scope",
                "restaurant:read",
                "state",
                STATE,
                "resource",
                RESOURCE,
                "code_challenge",
                challenge(verifier),
                "code_challenge_method",
                "S256"));
    parts.putAll(change);
    parts.values().removeIf(String::isEmpty);
    return parts.entrySet().stream()
        .map(part -> part.getKey() + "=" + UriUtils.encode(part.getValue(), StandardCharsets.UTF_8))
        .collect(Collectors.joining("&"));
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

  private ResponseSpec authorize(String query) {
    return client
        .get()
        .uri(builder -> URI.create(builder.path("/oauth2/authorize").build() + "?" + query))
        .exchange();
  }

  private static URI location(ResponseSpec response) {
    return response.returnResult(String.class).getResponseHeaders().getLocation();
  }

  private static ResponseSpec request(ApiSession person, String step, String query) {
    return person.post("/api/v1/admin/program-requests/" + step, Map.of("query", query));
  }

  private static URI approve(ApiSession person, String query) {
    return URI.create(body(request(person, "approval", query), 200).path("redirectTo").asString());
  }

  private static Map<String, String> answer(URI address) {
    Map<String, String> answer = new HashMap<>();
    UriComponentsBuilder.fromUri(address)
        .build()
        .getQueryParams()
        .toSingleValueMap()
        .forEach((name, value) -> answer.put(name, UriUtils.decode(value, StandardCharsets.UTF_8)));
    return answer;
  }

  private ResponseSpec exchange(String code) {
    return exchange(code, Map.of());
  }

  private ResponseSpec exchange(String code, Map<String, String> change) {
    Map<String, String> request =
        new HashMap<>(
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
                verifier));
    request.putAll(change);
    return token(request);
  }

  private ResponseSpec refresh(JsonNode tokens) {
    return token(
        Map.of(
            "grant_type",
            "refresh_token",
            "client_id",
            clientId,
            "refresh_token",
            tokens.path("refresh_token").asString()));
  }

  private Map<String, String> revocation(JsonNode tokens) {
    return Map.of("client_id", clientId, "token", tokens.path("refresh_token").asString());
  }

  private ResponseSpec token(Map<String, String> request) {
    return form("/oauth2/token", request);
  }

  private ResponseSpec form(String path, Map<String, String> request) {
    MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
    request.forEach(form::add);
    return client
        .post()
        .uri(path)
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .body(form)
        .exchange();
  }

  private static ResponseSpec allow(ApiSession person, boolean allowed) {
    return person.send(HttpMethod.PUT, SETTINGS, Map.of("allowed", allowed), headers -> {});
  }

  private static ResponseSpec disconnect(ApiSession person, String connection) {
    return person.send(HttpMethod.DELETE, CONNECTIONS + "/" + connection, null, headers -> {});
  }

  private static List<JsonNode> connections(ApiSession person) {
    return List.copyOf(body(person.get(CONNECTIONS), 200).path("content").values());
  }

  private void updateSessions(String change) {
    JdbcClient.create(dataSource)
        .sql("update program_sessions set %s where tenant_id = ?".formatted(change))
        .param(tenant.getId())
        .update();
  }

  private long audited(String action) {
    return JdbcClient.create(dataSource)
        .sql("select count(*) from audit_events where tenant_id = ? and action = ?")
        .params(tenant.getId(), action)
        .query(Long.class)
        .single();
  }

  private static JsonNode body(ResponseSpec response, int status) {
    return JsonMapper.shared()
        .readTree(
            response
                .expectStatus()
                .isEqualTo(status)
                .expectBody()
                .returnResult()
                .getResponseBody());
  }

  private static void refuse(ResponseSpec response, String error) {
    response
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.error")
        .isEqualTo(error)
        .jsonPath("$.access_token")
        .doesNotExist();
  }

  private static void refuseRequest(ResponseSpec response) {
    response
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_PROGRAM_REQUEST");
  }
}
