package dev.manish.dishpatch.identity.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.domain.RefreshTokenReused;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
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
import org.springframework.security.authentication.password.CompromisedPasswordChecker;
import org.springframework.security.authentication.password.CompromisedPasswordDecision;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sign-up, sign-in, refresh and logout through the whole filter chain (security, tenant resolution)
 * against Postgres. Rows are committed, as in production, so each test uses its own tenant.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
@RecordApplicationEvents
class SignInIT {

  private final String email = TestData.email();
  private final String password = TestData.password();
  private final String wrongPassword = TestData.password();

  @Autowired private MockMvc mvc;
  @Autowired private UserRepository users;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;
  @Autowired private ApplicationEvents events;

  // The Have I Been Pwned service is not called from tests.
  @MockitoBean private CompromisedPasswordChecker compromisedPasswords;

  private JdbcClient jdbc;
  private String slug;
  private UUID tenantId;

  @BeforeEach
  void setUp() {
    given(compromisedPasswords.check(anyString()))
        .willReturn(new CompromisedPasswordDecision(false));
    jdbc = JdbcClient.create(dataSource);
    slug = "t-" + UUID.randomUUID();
    tenantId = UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(tenantId, slug, slug)
        .update();
  }

  @Test
  void register_thenLogin_returnsCustomerTokenAndRefreshCookie() throws Exception {
    register(email.toUpperCase(Locale.ROOT), password).andExpect(status().isAccepted());

    MvcResult result = login(email, password).andExpect(status().isOk()).andReturn();

    assertThat(result.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
    Map<?, ?> body = json.readValue(result.getResponse().getContentAsString(), Map.class);
    assertThat(body.get("tokenType")).isEqualTo("Bearer");
    Map<?, ?> claims = claims((String) body.get("accessToken"));
    assertThat(claims.get("aud")).isEqualTo("customer");
    assertThat(claims.get("roles")).isEqualTo(List.of("CUSTOMER"));
    assertThat(claims.get("tenant")).isEqualTo(tenantId.toString());

    String setCookie = result.getResponse().getHeader("Set-Cookie");
    assertThat(setCookie)
        .startsWith(SignInController.REFRESH_COOKIE + "=")
        .contains("Path=/api/v1/auth")
        .contains("HttpOnly")
        .contains("Secure")
        .contains("SameSite=Strict")
        .contains("Max-Age=");
    Cookie cookie = result.getResponse().getCookie(SignInController.REFRESH_COOKIE);
    assertThat(
            jdbc.sql("select count(*) from refresh_tokens where token_hash = ? and tenant_id = ?")
                .params(sha256(cookie.getValue()), tenantId)
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  @Test
  void register_takenEmail_answersTheSameAndKeepsTheFirstAccount() throws Exception {
    String another = TestData.password();
    register(email, password).andExpect(status().isAccepted());
    register(email.toUpperCase(Locale.ROOT), another).andExpect(status().isAccepted());

    login(email, password).andExpect(status().isOk());
    login(email, another).andExpect(status().isUnauthorized());
  }

  @Test
  void register_shortPassword_isRefusedByThePolicy() throws Exception {
    register(email, "short")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("PASSWORD_TOO_SHORT"));
  }

  @Test
  void login_wrongPasswordAndUnknownEmail_getTheSameRefusal() throws Exception {
    saveUser(email, Role.CUSTOMER);

    String wrongPasswordAnswer =
        login(email, wrongPassword)
            .andExpect(status().isUnauthorized())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String unknownEmailAnswer =
        login(TestData.email(), wrongPassword)
            .andExpect(status().isUnauthorized())
            .andReturn()
            .getResponse()
            .getContentAsString();

    Map<?, ?> first = json.readValue(wrongPasswordAnswer, Map.class);
    Map<?, ?> second = json.readValue(unknownEmailAnswer, Map.class);
    assertThat(first.get("code")).isEqualTo("INVALID_CREDENTIALS");
    for (String field : new String[] {"code", "title", "detail", "status", "type"}) {
      assertThat(second.get(field)).as(field).isEqualTo(first.get(field));
    }
  }

  @Test
  void login_fiveWrongPasswords_locksTheAccountUntilTheLockRunsOut() throws Exception {
    User user = saveUser(email, Role.CUSTOMER);
    for (int i = 0; i < 5; i++) {
      login(email, wrongPassword).andExpect(status().isUnauthorized());
    }
    assertThat(failedCount(user)).isEqualTo(5);
    Instant lockedUntil = lockedUntil(user);
    assertThat(lockedUntil).isAfter(Instant.now().plusSeconds(50));

    // Locked: the right password gets the same refusal as a wrong one.
    login(email, password)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

    // A wrong password during the lock is refused without counting or stretching it (KAN-239).
    login(email, wrongPassword)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    assertThat(failedCount(user)).isEqualTo(5);
    assertThat(lockedUntil(user)).isEqualTo(lockedUntil);

    // Once the lock runs out, the right password signs in and clears the count.
    jdbc.sql("update users set locked_until = now() - interval '1 second' where id = ?")
        .param(user.getId())
        .update();
    login(email, password).andExpect(status().isOk());
    assertThat(failedCount(user)).isZero();
    assertThat(lockedUntil(user)).isNull();
  }

  @Test
  void login_wrongPasswordAfterTheLockRunsOut_locksAgainForTwiceAsLong() throws Exception {
    User user = saveUser(email, Role.CUSTOMER);
    for (int i = 0; i < 5; i++) {
      login(email, wrongPassword).andExpect(status().isUnauthorized());
    }
    jdbc.sql("update users set locked_until = now() - interval '1 second' where id = ?")
        .param(user.getId())
        .update();

    // The count kept through the lock, so the next wrong password locks again, for twice as long.
    // The time is taken before the request, so a slow run cannot make the check fail.
    Instant beforeWrongPassword = Instant.now();
    login(email, wrongPassword).andExpect(status().isUnauthorized());

    assertThat(failedCount(user)).isEqualTo(6);
    assertThat(lockedUntil(user)).isAfter(beforeWrongPassword.plusSeconds(110));
  }

  @Test
  @SuppressWarnings("try")
  void login_wrongPasswords_leaveTheSameEmailInAnotherTenantAlone() throws Exception {
    final User user = saveUser(email, Role.CUSTOMER);
    UUID otherTenant = UUID.randomUUID();
    String otherSlug = "t-" + otherTenant;
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(otherTenant, otherSlug, otherSlug)
        .update();
    User other;
    try (TenantContext.Scope scope = TenantContext.open(otherTenant)) {
      other = users.save(new User(email, passwordEncoder.encode(password), "Ana", Role.CUSTOMER));
    }

    for (int i = 0; i < 5; i++) {
      login(email, wrongPassword).andExpect(status().isUnauthorized());
    }

    assertThat(failedCount(user)).isEqualTo(5);
    assertThat(failedCount(other)).isZero();
    assertThat(lockedUntil(other)).isNull();
  }

  @Test
  void login_staffUser_getsStaffToken() throws Exception {
    saveUser(email, Role.MANAGER);

    MvcResult result = login(email, password).andExpect(status().isOk()).andReturn();

    Map<?, ?> body = json.readValue(result.getResponse().getContentAsString(), Map.class);
    Map<?, ?> claims = claims((String) body.get("accessToken"));
    assertThat(claims.get("aud")).isEqualTo("staff");
    assertThat(claims.get("roles")).isEqualTo(List.of("MANAGER"));
  }

  @Test
  void login_disabledUser_isRefused() throws Exception {
    User user = saveUser(email, Role.CUSTOMER);
    user.disable();
    asTenant(() -> users.save(user));

    login(email, password)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
  }

  @Test
  void login_accountOfAnotherTenant_isRefused() throws Exception {
    saveUser(email, Role.CUSTOMER);
    String otherSlug = "t-" + UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(UUID.randomUUID(), otherSlug, otherSlug)
        .update();

    mvc.perform(
            post("/api/v1/auth/login")
                .with(csrf())
                .header("X-Tenant", otherSlug)
                .contentType(MediaType.APPLICATION_JSON)
                .content(credentials(email, password)))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void login_withoutCsrfToken_isForbidden() throws Exception {
    saveUser(email, Role.CUSTOMER);

    mvc.perform(
            post("/api/v1/auth/login")
                .header("X-Tenant", slug)
                .contentType(MediaType.APPLICATION_JSON)
                .content(credentials(email, password)))
        .andExpect(status().isForbidden());
  }

  @Test
  void login_overlongPassword_isRefusedNotAnError() throws Exception {
    saveUser(email, Role.CUSTOMER);

    login(email, "x".repeat(200)).andExpect(status().isUnauthorized());
  }

  @Test
  void login_bcryptHash_isReplacedWithArgon2idAndKeepsWorking() throws Exception {
    User user =
        asTenant(() ->
            users.save(
                new User(
                    email,
                    "{bcrypt}" + new BCryptPasswordEncoder(12).encode(password),
                    "Ana",
                    Role.CUSTOMER)));

    login(email, password).andExpect(status().isOk());

    String stored = asTenant(() -> users.findById(user.getId()).orElseThrow().getPasswordHash());
    assertThat(stored).startsWith("{argon2id}$argon2id$");
    assertThat(passwordEncoder.matches(password, stored)).isTrue();
    login(email, password).andExpect(status().isOk());
    login(email, wrongPassword).andExpect(status().isUnauthorized());
  }

  @Test
  void refresh_rotatesTheRefreshToken() throws Exception {
    saveUser(email, Role.CUSTOMER);
    Cookie first = refreshCookie(login(email, password));

    MvcResult result =
        refresh(first)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tokenType").value("Bearer"))
            .andReturn();

    Cookie second = result.getResponse().getCookie(SignInController.REFRESH_COOKIE);
    assertThat(second.getValue()).isNotEqualTo(first.getValue());
    assertThat(result.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
    assertThat(
            jdbc.sql("select used_at is not null from refresh_tokens where token_hash = ?")
                .param(sha256(first.getValue()))
                .query(Boolean.class)
                .single())
        .isTrue();
    refresh(second).andExpect(status().isOk());
  }

  @Test
  void refresh_withoutCsrfToken_isForbidden() throws Exception {
    saveUser(email, Role.CUSTOMER);
    Cookie cookie = refreshCookie(login(email, password));

    mvc.perform(post("/api/v1/auth/refresh").header("X-Tenant", slug).cookie(cookie))
        .andExpect(status().isForbidden());
  }

  @Test
  void refresh_withoutCookie_isRefused() throws Exception {
    mvc.perform(post("/api/v1/auth/refresh").header("X-Tenant", slug).with(csrf()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
  }

  @Test
  void refresh_sameTokenTwiceWithinGrace_keepsBothTabsSignedIn() throws Exception {
    saveUser(email, Role.CUSTOMER);
    Cookie first = refreshCookie(login(email, password));

    Cookie tabOne = refreshCookie(refresh(first).andExpect(status().isOk()));
    Cookie tabTwo = refreshCookie(refresh(first).andExpect(status().isOk()));

    refresh(tabOne).andExpect(status().isOk());
    refresh(tabTwo).andExpect(status().isOk());
  }

  @Test
  void refresh_usedTokenAfterGrace_endsTheWholeSession() throws Exception {
    User user = saveUser(email, Role.CUSTOMER);
    Cookie stolen = refreshCookie(login(email, password));
    Cookie current = refreshCookie(refresh(stolen).andExpect(status().isOk()));
    jdbc.sql(
            "update refresh_tokens set used_at = used_at - interval '1 minute' where token_hash ="
                + " ?")
        .param(sha256(stolen.getValue()))
        .update();

    refresh(stolen)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));

    refresh(current).andExpect(status().isUnauthorized());
    assertThat(
            events.stream(RefreshTokenReused.class)
                .filter(event -> event.userId().equals(user.getId())))
        .hasSize(1);
  }

  @Test
  void refresh_expiredToken_isRefused() throws Exception {
    saveUser(email, Role.CUSTOMER);
    Cookie cookie = refreshCookie(login(email, password));
    jdbc.sql(
            "update refresh_tokens set expires_at = now() - interval '1 second'"
                + " where token_hash = ?")
        .param(sha256(cookie.getValue()))
        .update();

    refresh(cookie).andExpect(status().isUnauthorized());
  }

  @Test
  void refresh_fromAnotherTenant_isRefused() throws Exception {
    saveUser(email, Role.CUSTOMER);
    Cookie cookie = refreshCookie(login(email, password));
    String otherSlug = "t-" + UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(UUID.randomUUID(), otherSlug, otherSlug)
        .update();

    mvc.perform(
            post("/api/v1/auth/refresh").header("X-Tenant", otherSlug).cookie(cookie).with(csrf()))
        .andExpect(status().isUnauthorized());
    refresh(cookie).andExpect(status().isOk());
  }

  @Test
  void refresh_afterPasswordChange_isRefused() throws Exception {
    User user = saveUser(email, Role.CUSTOMER);
    Cookie cookie = refreshCookie(login(email, password));

    asTenant(() -> {
      User stored = users.findById(user.getId()).orElseThrow();
      stored.changePassword(passwordEncoder.encode(TestData.password()));
      return users.save(stored);
    });

    refresh(cookie).andExpect(status().isUnauthorized());
  }

  @Test
  void refresh_afterRoleChange_isRefused() throws Exception {
    User user = saveUser(email, Role.STAFF);
    Cookie cookie = refreshCookie(login(email, password));

    asTenant(() -> {
      User stored = users.findWithRolesById(user.getId()).orElseThrow();
      stored.grant(Role.MANAGER);
      return users.save(stored);
    });

    refresh(cookie).andExpect(status().isUnauthorized());
  }

  @Test
  void refresh_afterAccountDisabled_isRefused() throws Exception {
    User user = saveUser(email, Role.CUSTOMER);
    Cookie cookie = refreshCookie(login(email, password));

    asTenant(() -> {
      User stored = users.findById(user.getId()).orElseThrow();
      stored.disable();
      return users.save(stored);
    });

    refresh(cookie).andExpect(status().isUnauthorized());
  }

  @Test
  void logout_endsTheSessionAndClearsTheCookie() throws Exception {
    saveUser(email, Role.CUSTOMER);
    Cookie cookie = refreshCookie(login(email, password));

    MvcResult result =
        mvc.perform(
                post("/api/v1/auth/logout").header("X-Tenant", slug).cookie(cookie).with(csrf()))
            .andExpect(status().isNoContent())
            .andReturn();

    assertThat(result.getResponse().getHeader("Set-Cookie"))
        .startsWith(SignInController.REFRESH_COOKIE + "=;")
        .contains("Max-Age=0")
        .contains("Path=/api/v1/auth");
    refresh(cookie).andExpect(status().isUnauthorized());
  }

  @Test
  void logout_withoutCookie_stillSucceeds() throws Exception {
    mvc.perform(post("/api/v1/auth/logout").header("X-Tenant", slug).with(csrf()))
        .andExpect(status().isNoContent());
  }

  @Test
  void logoutAll_endsEverySessionOfTheUser() throws Exception {
    saveUser(email, Role.CUSTOMER);
    MvcResult laptop = login(email, password).andReturn();
    Cookie phone = refreshCookie(login(email, password));
    String accessToken =
        (String)
            json.readValue(laptop.getResponse().getContentAsString(), Map.class).get("accessToken");

    mvc.perform(
            post("/api/v1/auth/logout-all")
                .header("X-Tenant", slug)
                .header("Authorization", "Bearer " + accessToken))
        .andExpect(status().isNoContent());

    refresh(laptop.getResponse().getCookie(SignInController.REFRESH_COOKIE))
        .andExpect(status().isUnauthorized());
    refresh(phone).andExpect(status().isUnauthorized());
    // The access token already issued stops working at once too, not at its expiry (KAN-249).
    mvc.perform(
            post("/api/v1/auth/logout-all")
                .header("X-Tenant", slug)
                .header("Authorization", "Bearer " + accessToken))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("ACCESS_TOKEN_OUTDATED"))
        .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, containsString("invalid_token")));
  }

  @Test
  void logoutAll_withoutAccessToken_isUnauthorized() throws Exception {
    mvc.perform(post("/api/v1/auth/logout-all").header("X-Tenant", slug).with(csrf()))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void accessToken_afterDemotion_isRefusedAtOnce() throws Exception {
    User user = saveUser(email, Role.MANAGER);
    String token = accessToken(login(email, password));
    adminLocations(token).andExpect(status().isOk());

    asTenant(() -> {
      User stored = users.findWithRolesById(user.getId()).orElseThrow();
      stored.changeStaffRole(Role.STAFF);
      return users.save(stored);
    });

    // Not at expiry: the very next request with the old token is refused (KAN-249).
    adminLocations(token).andExpect(status().isUnauthorized());
  }

  @Test
  void accessToken_afterDisable_isRefusedAtOnce() throws Exception {
    User user = saveUser(email, Role.MANAGER);
    String token = accessToken(login(email, password));
    adminLocations(token).andExpect(status().isOk());

    asTenant(() -> {
      User stored = users.findById(user.getId()).orElseThrow();
      stored.disable();
      return users.save(stored);
    });

    adminLocations(token).andExpect(status().isUnauthorized());
  }

  @Test
  void accessToken_afterPasswordChange_isRefusedAtOnce() throws Exception {
    User user = saveUser(email, Role.MANAGER);
    String token = accessToken(login(email, password));
    adminLocations(token).andExpect(status().isOk());

    asTenant(() -> {
      User stored = users.findById(user.getId()).orElseThrow();
      stored.changePassword(passwordEncoder.encode(TestData.password()));
      return users.save(stored);
    });

    adminLocations(token).andExpect(status().isUnauthorized());
  }

  @Test
  void refresh_familyPastItsAbsoluteCap_isRefused() throws Exception {
    saveUser(email, Role.STAFF);
    Cookie cookie = refreshCookie(login(email, password));
    // The family cap is seven days for staff (KAN-250); move it into the past, as active
    // refreshing up to the cap would find it.
    jdbc.sql(
            "update refresh_tokens set family_expires_at = now() - interval '1 second',"
                + " expires_at = now() + interval '1 day' where tenant_id = ?")
        .param(tenantId)
        .update();

    refresh(cookie).andExpect(status().isUnauthorized());
  }

  private String accessToken(ResultActions login) throws Exception {
    return (String)
        json.readValue(login.andReturn().getResponse().getContentAsString(), Map.class)
            .get("accessToken");
  }

  private ResultActions adminLocations(String token) throws Exception {
    return mvc.perform(
        get("/api/v1/admin/locations")
            .header("X-Tenant", slug)
            .header("Authorization", "Bearer " + token));
  }

  private ResultActions refresh(Cookie cookie) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/refresh").header("X-Tenant", slug).cookie(cookie).with(csrf()));
  }

  private static Cookie refreshCookie(ResultActions response) {
    return response.andReturn().getResponse().getCookie(SignInController.REFRESH_COOKIE);
  }

  private ResultActions register(String email, String password) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/register")
            .with(csrf())
            .header("X-Tenant", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                json.writeValueAsString(
                    Map.of("email", email, "password", password, "name", "Ana"))));
  }

  private ResultActions login(String email, String password) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/login")
            .with(csrf())
            .header("X-Tenant", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(credentials(email, password)));
  }

  private String credentials(String email, String password) {
    return json.writeValueAsString(Map.of("email", email, "password", password));
  }

  private User saveUser(String email, Role role) {
    return asTenant(
        () -> users.save(new User(email, passwordEncoder.encode(password), "Ana", role)));
  }

  /** Runs repository work for the test's tenant, which the repositories require to be bound. */
  @SuppressWarnings("try")
  private <T> T asTenant(Supplier<T> work) {
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return work.get();
    }
  }

  private int failedCount(User user) {
    return jdbc.sql("select failed_login_count from users where id = ?")
        .param(user.getId())
        .query(Integer.class)
        .single();
  }

  private Instant lockedUntil(User user) {
    return jdbc.sql("select locked_until from users where id = ?")
        .param(user.getId())
        .query((rs, row) -> Optional.ofNullable(rs.getTimestamp(1)))
        .single()
        .map(Timestamp::toInstant)
        .orElse(null);
  }

  private Map<?, ?> claims(String token) {
    String payload = token.split("\\.")[1];
    return json.readValue(Base64.getUrlDecoder().decode(payload), Map.class);
  }

  private static String sha256(String value) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII)));
  }
}
