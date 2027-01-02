package dev.manish.dishpatch.identity.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import java.util.Map;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The signed-in user's profile, through the whole filter chain against Postgres (KAN-63). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class ProfileIT {

  private static final String ME = "/api/v1/me";
  private static final String MERGE_PATCH = "application/merge-patch+json";

  private final String email = TestData.email();
  private final String password = TestData.password();

  @Autowired private MockMvc mvc;
  @Autowired private UserRepository users;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  // The Have I Been Pwned service is not called from tests.
  @MockitoBean private CompromisedPasswordChecker compromisedPasswords;

  private JdbcClient jdbc;
  private String slug;
  private UUID tenantId;
  private User ana;
  private String token;

  @BeforeEach
  void setUp() throws Exception {
    given(compromisedPasswords.check(anyString()))
        .willReturn(new CompromisedPasswordDecision(false));
    jdbc = JdbcClient.create(dataSource);
    slug = "t-" + UUID.randomUUID();
    tenantId = UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(tenantId, slug, slug)
        .update();
    ana =
        inTransaction(() -> {
          User user = new User(email, passwordEncoder.encode(password), "Ana", Role.STAFF);
          user.grant(Role.MANAGER);
          return users.save(user);
        });
    token = signIn();
  }

  @Test
  void get_returnsTheProfileAndItsVersion_withNothingInternal() throws Exception {
    MvcResult result =
        read()
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.ETAG, etag(version())))
            .andExpect(jsonPath("$.id").value(ana.getId().toString()))
            .andExpect(jsonPath("$.email").value(email))
            .andExpect(jsonPath("$.emailVerified").value(false))
            .andExpect(jsonPath("$.name").value("Ana"))
            .andExpect(jsonPath("$.roles[0]").value("STAFF"))
            .andExpect(jsonPath("$.roles[1]").value("MANAGER"))
            .andExpect(jsonPath("$.managedLocationIds").isEmpty())
            .andExpect(jsonPath("$.seesPay").value(false))
            .andExpect(matchesContract())
            .andReturn();

    JsonNode body = json.readTree(result.getResponse().getContentAsString());
    assertThat(body.propertyNames())
        .containsExactlyInAnyOrder(
            "id", "email", "emailVerified", "name", "roles", "managedLocationIds", "seesPay");
  }

  @Test
  void get_withoutToken_isRefused() throws Exception {
    mvc.perform(get(ME).header("X-Tenant", slug)).andExpect(status().isUnauthorized());
  }

  @Test
  void get_withCurrentEtag_answersNotModified() throws Exception {
    String etag = read().andReturn().getResponse().getHeader(HttpHeaders.ETAG);

    mvc.perform(
            get(ME)
                .header("X-Tenant", slug)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.IF_NONE_MATCH, etag))
        .andExpect(status().isNotModified());
  }

  @Test
  void patch_changesTheName_andReturnsTheNewVersion() throws Exception {
    long before = version();

    update(etag(before), Map.of("name", "Ana Lima"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Ana Lima"))
        .andExpect(header().string(HttpHeaders.ETAG, etag(before + 1)))
        .andExpect(matchesContract());

    assertThat(currentName()).isEqualTo("Ana Lima");
  }

  @Test
  void patch_withNoProperties_changesNothing() throws Exception {
    long before = version();

    update(etag(before), Map.of())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Ana"))
        .andExpect(header().string(HttpHeaders.ETAG, etag(before)));
  }

  @Test
  void patch_withoutIfMatch_isRefusedWith428() throws Exception {
    update(null, Map.of("name", "Ana Lima"))
        .andExpect(status().isPreconditionRequired())
        .andExpect(jsonPath("$.code").value("PRECONDITION_REQUIRED"))
        .andExpect(matchesContract());

    assertThat(currentName()).isEqualTo("Ana");
  }

  @Test
  void patch_withStaleVersion_isRefusedWith412() throws Exception {
    update(etag(version() - 1), Map.of("name", "Ana Lima"))
        .andExpect(status().isPreconditionFailed())
        .andExpect(jsonPath("$.code").value("PRECONDITION_FAILED"))
        .andExpect(matchesContract());

    assertThat(currentName()).isEqualTo("Ana");
  }

  @Test
  void patch_cannotChangeTheEmailOrAnyOtherField() throws Exception {
    String ifMatch = etag(version());

    update(ifMatch, Map.of("email", TestData.email())).andExpect(status().isBadRequest());
    update(ifMatch, Map.of("roles", new String[] {"OWNER"})).andExpect(status().isBadRequest());

    assertThat(
            jdbc.sql("select email from users where id = ?")
                .param(ana.getId())
                .query(String.class)
                .single())
        .isEqualTo(email);
  }

  @Test
  void patch_refusesNullOrBlankName() throws Exception {
    String ifMatch = etag(version());

    update(ifMatch, "{\"name\": null}").andExpect(status().isBadRequest());
    update(ifMatch, Map.of("name", "   "))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.errors[0].field").value("name"));

    assertThat(currentName()).isEqualTo("Ana");
  }

  @Test
  void patch_needsTheMergePatchMediaType() throws Exception {
    mvc.perform(
            patch(ME)
                .with(csrf())
                .header("X-Tenant", slug)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.IF_MATCH, etag(version()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"Ana Lima\"}"))
        .andExpect(status().isUnsupportedMediaType());
  }

  @Test
  void disabledAccount_cannotReadItsProfile() throws Exception {
    jdbc.sql("update users set status = 'DISABLED' where id = ?").param(ana.getId()).update();

    // The access token is refused at once, as for any access change (KAN-249).
    read()
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("ACCESS_TOKEN_OUTDATED"));
  }

  private ResultActions read() throws Exception {
    return mvc.perform(
        get(ME).header("X-Tenant", slug).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
  }

  private ResultActions update(String ifMatch, Object body) throws Exception {
    var request =
        patch(ME)
            .with(csrf())
            .header("X-Tenant", slug)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .contentType(MERGE_PATCH)
            .content(body instanceof String raw ? raw : json.writeValueAsString(body));
    if (ifMatch != null) {
      request.header(HttpHeaders.IF_MATCH, ifMatch);
    }
    return mvc.perform(request);
  }

  private String signIn() throws Exception {
    MvcResult result =
        mvc.perform(
                post("/api/v1/auth/login")
                    .with(csrf())
                    .header("X-Tenant", slug)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("email", email, "password", password))))
            .andExpect(status().isOk())
            .andReturn();
    return json.readTree(result.getResponse().getContentAsString()).get("accessToken").asString();
  }

  private static String etag(long version) {
    return IfMatch.etag(version).formattedTag();
  }

  private long version() {
    return jdbc.sql("select version from users where id = ?")
        .param(ana.getId())
        .query(Long.class)
        .single();
  }

  private String currentName() {
    return jdbc.sql("select name from users where id = ?")
        .param(ana.getId())
        .query(String.class)
        .single();
  }

  /** Runs repository work for the test's tenant, which the repositories require to be bound. */
  @SuppressWarnings("try")
  private <T> T inTransaction(Supplier<T> work) {
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return transactions.execute(status -> work.get());
    }
  }
}
