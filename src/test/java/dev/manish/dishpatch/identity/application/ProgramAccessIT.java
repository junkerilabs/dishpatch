package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.OutsideProgram;
import dev.manish.dishpatch.identity.domain.ProgramConnection;
import dev.manish.dishpatch.identity.domain.ProgramScope;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.OutsideProgramRepository;
import dev.manish.dishpatch.identity.infrastructure.ProgramConnectionRepository;
import dev.manish.dishpatch.identity.infrastructure.ProgramSessionRows;
import dev.manish.dishpatch.identity.infrastructure.ProgramSessionRows.CodeRequest;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

/**
 * Outside programs in an installation that has no approval page (KAN-372), as shipped, and the
 * nightly cleanup. What happens with one is in {@code ProgramAccessE2eIT}.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class ProgramAccessIT {

  @Autowired private WebApplicationContext context;
  @Autowired private ProgramAccess access;
  @Autowired private ProgramAccessCleanup cleanup;
  @Autowired private TenantRepository tenants;
  @Autowired private UserRepository users;
  @Autowired private OutsideProgramRepository programs;
  @Autowired private ProgramConnectionRepository connections;
  @Autowired private ProgramSessionRows sessions;
  @Autowired private TransactionTemplate transactions;

  @ParameterizedTest
  @CsvSource({
    "GET,/.well-known/oauth-authorization-server",
    "POST,/oauth2/register",
    "GET,/oauth2/authorize",
    "POST,/oauth2/token",
    "POST,/oauth2/revoke",
    "POST,/mcp"
  })
  void withoutAnApprovalPage_noAddressIsServed(String method, String path) throws Exception {
    int status =
        MockMvcBuilders.webAppContextSetup(context)
            .apply(springSecurity())
            .build()
            .perform(request(HttpMethod.valueOf(method), path))
            .andReturn()
            .getResponse()
            .getStatus();

    assertThat(status).isIn(401, 403);
  }

  @Test
  void withoutAnApprovalPage_nobodyCanTurnItOnOrApprove() {
    Tenant tenant = newTenant();
    TwoTenants.as(
        tenant,
        () -> {
          assertThat(access.current()).isEqualTo(new ProgramAccess.Switch(false, false));
          assertNotAvailable(() -> access.allow(true));
          assertNotAvailable(() -> access.review("client_id=a"));
          assertNotAvailable(() -> access.approve("client_id=a", UUID.randomUUID(), 0));
          assertNotAvailable(() -> access.refuse("client_id=a"));
          access.allow(false);
          return null;
        });
  }

  private static void assertNotAvailable(ThrowingCallable call) {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(call)
        .extracting(DomainException::code)
        .isEqualTo(IdentityErrorCode.PROGRAM_ACCESS_NOT_AVAILABLE);
  }

  @Test
  void cleanup_removesWhatExpired_andProgramsNobodyUses() {
    Instant now = Instant.now();
    Instant longAgo = now.minus(Duration.ofDays(31));
    OutsideProgram used = program(longAgo);
    OutsideProgram abandoned = program(longAgo);
    final OutsideProgram unused = program(longAgo);
    final OutsideProgram justRegistered = program(now.minus(Duration.ofDays(29)));
    Tenant tenant = newTenant();
    UUID kept = connect(tenant, used, longAgo, now.plusSeconds(60));
    UUID expired = connect(tenant, abandoned, longAgo, now.minusSeconds(60));
    UUID beingApproved = connect(tenant, used, now, now.minusSeconds(60));

    cleanup.run(now);

    TwoTenants.as(
        tenant,
        () -> {
          assertThat(connections.findById(kept)).isPresent();
          assertThat(connections.findById(expired)).isEmpty();
          assertThat(connections.findById(beingApproved)).isPresent();
          return null;
        });
    assertThat(programs.findByClientId(used.getClientId())).isPresent();
    assertThat(programs.findByClientId(justRegistered.getClientId())).isPresent();
    assertThat(programs.findByClientId(unused.getClientId())).isEmpty();
    assertThat(programs.findByClientId(abandoned.getClientId())).isEmpty();
  }

  private Tenant newTenant() {
    String slug = "programs-" + UUID.randomUUID();
    return tenants.save(new Tenant(slug, slug));
  }

  private OutsideProgram program(Instant lastUsed) {
    return programs.saveAndFlush(
        new OutsideProgram(
            TestData.hex(43), "Assistant", List.of("https://assistant.example.com/"), lastUsed));
  }

  /** A connection with one session. */
  private UUID connect(
      Tenant tenant, OutsideProgram program, Instant approvedAt, Instant expiresAt) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              User owner =
                  users.save(new User(TestData.email(), TestData.hex(60), "Ana", Role.OWNER));
              ProgramConnection connection = new ProgramConnection(owner, program);
              connection.approve(List.of(ProgramScope.READ), approvedAt);
              UUID id = connections.saveAndFlush(connection).getId();
              sessions.insert(
                  UUID.randomUUID(),
                  id,
                  new CodeRequest(
                      "https://api.example.com/mcp",
                      "https://assistant.example.com/",
                      TestData.hex(43)),
                  TestData.hex(64),
                  expiresAt);
              return id;
            }));
  }
}
