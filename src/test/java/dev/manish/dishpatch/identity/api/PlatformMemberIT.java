package dev.manish.dishpatch.identity.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.application.AccountEmails;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Operators help a tenant with its people, in the tenant's context (KAN-157). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
// The scope variables are only closed, never read, which javac's "try" lint reports.
@SuppressWarnings("try")
class PlatformMemberIT {

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenants;
  @Autowired private UserRepository users;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  @MockitoSpyBean private AccountEmails emails;

  private Tenant tenant;
  private UUID operatorId;
  private String members;

  @BeforeEach
  void createTenant() {
    tenant = tenants.save(new Tenant("members-%s".formatted(UUID.randomUUID()), "Members"));
    operatorId = UUID.randomUUID();
    members = "/api/v1/platform/tenants/%s/members".formatted(tenant.getId());
  }

  @Test
  void invite_firstOwner_isPendingUntilTheyChoosePassword() throws Exception {
    String ownerEmail = TestData.email();
    String id =
        id(
            asOperator(
                    post(invitations())
                        .content(invite(ownerEmail.toUpperCase(Locale.ROOT), "OWNER")))
                .andExpect(status().isCreated())
                .andExpect(matchesContract())
                .andExpect(jsonPath("$.roles[0]").value("OWNER"))
                .andExpect(jsonPath("$.invitedAt").exists()));

    asOperator(get(members).param("invited", "true"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content[0].id").value(id));
    asOperator(get(members).param("invited", "false"))
        .andExpect(jsonPath("$.page.totalElements").value(0));
    asOperator(post(invitations()).content(invite(ownerEmail, "STAFF")))
        .andExpect(status().isConflict());
    asOperator(post(invitations()).content(invite(TestData.email(), "CUSTOMER")))
        .andExpect(status().isForbidden());
    verify(emails).scheduleInvitation(eq(UUID.fromString(id)), any());
    assertThat(tenantLog()).contains("OPERATOR:USER_INVITED");
  }

  @Test
  void resendAndRevoke_workOnlyWhileTheInvitationIsPending() throws Exception {
    String id =
        id(
            asOperator(post(invitations()).content(invite(TestData.email(), "STAFF")))
                .andExpect(status().isCreated()));

    asOperator(post(invitation(id))).andExpect(status().isOk()).andExpect(matchesContract());
    verify(emails, times(2)).scheduleInvitation(eq(UUID.fromString(id)), any());

    asOperator(delete(invitation(id)))
        .andExpect(status().isNoContent())
        .andExpect(matchesContract());
    asOperator(delete(invitation(id))).andExpect(status().isNotFound());
    assertThat(tenantLog())
        .contains("OPERATOR:USER_INVITATION_RESENT", "OPERATOR:USER_INVITATION_REVOKED");

    UUID active = saveUser(TestData.email(), Role.MANAGER);
    asOperator(post(invitation(active)))
        .andExpect(status().isConflict())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("INVITATION_NOT_PENDING"));
  }

  @Test
  void changeRole_keepsAnActiveOwner() throws Exception {
    UUID owner = saveUser(TestData.email(), Role.OWNER);
    UUID manager = saveUser(TestData.email(), Role.MANAGER);

    asOperator(put(role(owner)).content("{\"role\": \"STAFF\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("LAST_OWNER"));
    asOperator(put(role(manager)).content("{\"role\": \"OWNER\"}"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.roles").value(org.hamcrest.Matchers.hasItem("OWNER")));
    asOperator(put(role(owner)).content("{\"role\": \"STAFF\"}")).andExpect(status().isOk());
  }

  @Test
  void unknownTenant_isNotFound() throws Exception {
    asOperator(get("/api/v1/platform/tenants/%s/members".formatted(UUID.randomUUID())))
        .andExpect(status().isNotFound());
  }

  private UUID saveUser(String email, Role role) {
    try (TenantContext.Scope scope = TenantContext.open(tenant.getId())) {
      return transactions.execute(status -> {
        // A member in use, who confirmed the email; only such an account may be given a role.
        User user = new User(email, "{noop}x", TestData.fullName(), role);
        user.markEmailVerified(Instant.now());
        return users.save(user).getId();
      });
    }
  }

  private String id(ResultActions response) throws Exception {
    return json.readTree(response.andReturn().getResponse().getContentAsString())
        .get("id")
        .asString();
  }

  private ResultActions asOperator(MockHttpServletRequestBuilder request) throws Exception {
    String token =
        tokens.issueForOperator(operatorId, List.of("OPERATOR", "OPERATOR_ADMIN")).value();
    return mvc.perform(
        request
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token))
            .contentType(MediaType.APPLICATION_JSON));
  }

  private List<String> tenantLog() {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select actor_type || ':' || action from audit_events where tenant_id = ?
            and actor_id = ? order by created_at
            """)
        .params(tenant.getId(), operatorId)
        .query(String.class)
        .list();
  }

  private String invitations() {
    return "%s/invitations".formatted(members);
  }

  private String invitation(Object userId) {
    return "%s/%s/invitation".formatted(members, userId);
  }

  private String role(UUID userId) {
    return "%s/%s/role".formatted(members, userId);
  }

  private static String invite(String email, String role) {
    return "{\"email\": \"%s\", \"name\": \"%s\", \"role\": \"%s\"}"
        .formatted(email, TestData.fullName(), role);
  }
}
