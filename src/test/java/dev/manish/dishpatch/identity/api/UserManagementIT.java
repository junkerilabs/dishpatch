package dev.manish.dishpatch.identity.api;

import static dev.manish.dishpatch.support.Mailbox.text;
import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;
import dev.manish.dishpatch.identity.application.StaffManagement;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.StorefrontDomains;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestStaff;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Owners and managers manage the restaurant's users (KAN-70). */
@SpringBootTest(properties = "db-scheduler.polling-interval=200ms")
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class UserManagementIT {

  private static final String USERS = "/api/v1/admin/users";
  private static final String INVITATIONS = "/api/v1/admin/users/invitations";
  private static final String ACCOUNT_PASSWORD = TestData.password();
  private static final String ACTIVE = "{\"status\": \"ACTIVE\"}";
  private static final Pattern TOKEN_PARAM = Pattern.compile("\\?token=([A-Za-z0-9_-]+)");

  @RegisterExtension
  static final GreenMailExtension SMTP =
      new GreenMailExtension(ServerSetupTest.SMTP.dynamicPort())
          .withConfiguration(GreenMailConfiguration.aConfig().withDisabledAuthentication())
          .withPerMethodLifecycle(false);

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenants;
  @Autowired private UserRepository users;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;
  @Autowired private StaffManagement staffManagement;
  @Autowired private TransactionTemplate transaction;

  @MockitoBean private CompromisedPasswordChecker compromisedPasswords;

  private Tenant tenant;
  private User owner;
  private User manager;
  private User staff;
  private User customer;
  private String managerEmail;
  private String staffEmail;
  private String customerEmail;

  @DynamicPropertySource
  static void smtp(DynamicPropertyRegistry registry) {
    registry.add("spring.mail.host", () -> "127.0.0.1");
    registry.add("spring.mail.port", () -> SMTP.getSmtp().getPort());
  }

  @BeforeEach
  void setUp() {
    given(compromisedPasswords.check(anyString()))
        .willReturn(new CompromisedPasswordDecision(false));
    tenant = tenants.save(new Tenant("users-%s".formatted(UUID.randomUUID()), "Users"));
    managerEmail = TestData.email();
    staffEmail = TestData.email();
    // The _ and % in the local part are LIKE wildcards, so searching for them checks the escaping.
    customerEmail = "cara_50%%.%s".formatted(TestData.email());
    owner = save(TestData.email(), "Olga Owner", Role.OWNER);
    manager = save(managerEmail, "Max Manager", Role.MANAGER);
    staff = save(staffEmail, "Sam Staff", Role.STAFF);
    customer = save(customerEmail, "Cara Customer", Role.CUSTOMER);
  }

  @Test
  void list_filtersByRoleStatusAndText() throws Exception {
    as(owner, get(USERS))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.page.totalElements").value(4))
        .andExpect(jsonPath("$.content[0].name").value("Cara Customer"));
    as(owner, get(USERS).param("role", "MANAGER"))
        .andExpect(jsonPath("$.page.totalElements").value(1))
        .andExpect(jsonPath("$.content[0].email").value(managerEmail));
    as(owner, get(USERS).param("q", "SAM STAFF"))
        .andExpect(jsonPath("$.content[0].roles[0]").value("STAFF"));
    as(owner, get(USERS).param("q", "_50%"))
        .andExpect(jsonPath("$.page.totalElements").value(1))
        .andExpect(jsonPath("$.content[0].name").value("Cara Customer"));
    as(owner, get(USERS).param("q", "%")).andExpect(jsonPath("$.page.totalElements").value(1));
    as(owner, get(USERS).param("status", "DISABLED"))
        .andExpect(jsonPath("$.page.totalElements").value(0));
    as(owner, get(userPath(staff.getId())))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.status").value("ACTIVE"));
  }

  @Test
  void manager_seesOwnersAndTheirOwnLocationsPeople_neverCustomers() throws Exception {
    final UUID mine = location("mine");
    final UUID elsewhere = location("elsewhere");
    assign(manager, mine);
    assign(staff, mine);
    User colleague = save(TestData.email(), "Cole Colleague", Role.MANAGER);
    assign(colleague, mine);
    assign(colleague, elsewhere);
    User stranger = save(TestData.email(), "Stan Stranger", Role.STAFF);
    assign(stranger, elsewhere);
    save(TestData.email(), "Nora Newcomer", Role.STAFF);

    as(manager, get(USERS).param("sort", "name"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(
            jsonPath("$.content[*].name")
                .value(
                    contains(
                        "Cole Colleague",
                        "Max Manager",
                        "Nora Newcomer",
                        "Olga Owner",
                        "Sam Staff")));
    as(manager, get(USERS).param("q", customerEmail))
        .andExpect(jsonPath("$.page.totalElements").value(0));
    as(manager, get(userPath(owner.getId()))).andExpect(status().isOk());
    as(manager, get(userPath(colleague.getId()))).andExpect(status().isOk());
    for (User hidden : List.of(customer, stranger)) {
      as(manager, get(userPath(hidden.getId())))
          .andExpect(status().isNotFound())
          .andExpect(matchesContract());
      as(manager, put(rolePath(hidden.getId())).content("{\"role\": \"STAFF\"}"))
          .andExpect(status().isNotFound());
      as(manager, put(statusPath(hidden.getId())).content(disabled()))
          .andExpect(status().isNotFound());
    }
    as(owner, get(USERS)).andExpect(jsonPath("$.page.totalElements").value(7));
  }

  @Test
  void manager_changesOnlyPeopleWhoWorkNowhereElse() throws Exception {
    final UUID mine = location("mine");
    final UUID elsewhere = location("elsewhere");
    assign(manager, mine);
    assign(staff, mine);

    as(manager, put(statusPath(staff.getId())).content(disabled())).andExpect(status().isOk());
    as(manager, put(statusPath(staff.getId())).content(ACTIVE)).andExpect(status().isOk());

    assign(staff, elsewhere);
    as(manager, put(rolePath(staff.getId())).content("{\"role\": \"STAFF\"}"))
        .andExpect(status().isForbidden())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOCATION_NOT_ASSIGNED"));
    as(manager, put(statusPath(staff.getId())).content(disabled()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("LOCATION_NOT_ASSIGNED"));
    as(owner, put(statusPath(staff.getId())).content(disabled())).andExpect(status().isOk());
  }

  @Test
  void invite_verifiedRestaurantDomain_linksToItsStorefront() throws Exception {
    String domain = TestData.domain();
    StorefrontDomains.add(JdbcClient.create(dataSource), tenant.getId(), domain, Instant.now());
    String email = TestData.email();

    as(owner, post(INVITATIONS).content(invite(email, "Omar", "MANAGER")))
        .andExpect(status().isCreated());

    String mail = text(new Mailbox(SMTP).await("You're invited to join the team", email));
    assertThat(mail)
        .contains("https://%s/accept-invite?".formatted(domain))
        .doesNotContain("localhost:5173");
    assertThat(Mailbox.find(TOKEN_PARAM, mail)).isNotBlank();
  }

  @Test
  void invite_emailsLinkThatSetsThePasswordAndVerifiesTheEmail() throws Exception {
    String email = TestData.email();
    String chosenPassword = TestData.password();

    String id =
        id(
            as(owner, post(INVITATIONS).content(invite(email, "Nina", "MANAGER")))
                .andExpect(status().isCreated())
                .andExpect(matchesContract())
                .andExpect(jsonPath("$.roles[0]").value("MANAGER"))
                .andExpect(jsonPath("$.emailVerified").value(false)));

    String mail = text(new Mailbox(SMTP).await("You're invited to join the team", email));
    assertThat(mail).contains("http://localhost:5173/accept-invite?token=").contains("manager");
    reset(Mailbox.find(TOKEN_PARAM, mail), chosenPassword).andExpect(status().isNoContent());
    login(email, chosenPassword).andExpect(status().isOk());
    as(owner, get(userPath(id))).andExpect(jsonPath("$.emailVerified").value(true));
    assertThat(auditActions(id)).contains("USER_INVITED");
  }

  @Test
  void manager_cannotMakeManager_byAnyRoute() throws Exception {
    final String email = TestData.email();
    User formerManager = save(TestData.email(), "Fay Former", Role.MANAGER);
    as(manager, put(statusPath(formerManager.getId())).content(disabled()))
        .andExpect(status().isOk());

    for (MockHttpServletRequestBuilder attempt :
        List.of(
            post(INVITATIONS).content(invite(email, "New", "MANAGER")),
            put(rolePath(staff.getId())).content("{\"role\": \"MANAGER\"}"),
            put(statusPath(formerManager.getId())).content(ACTIVE))) {
      as(manager, attempt)
          .andExpect(status().isForbidden())
          .andExpect(matchesContract())
          .andExpect(jsonPath("$.code").value("ROLE_CHANGE_NOT_ALLOWED"));
    }

    as(owner, get(USERS).param("role", "MANAGER").param("status", "ACTIVE"))
        .andExpect(jsonPath("$.content[*].email").value(contains(managerEmail)));
    as(manager, post(INVITATIONS).content(invite(email, "New", "STAFF")))
        .andExpect(status().isCreated());
    as(owner, put(statusPath(formerManager.getId())).content(ACTIVE)).andExpect(status().isOk());
  }

  @Test
  void invite_takenEmailOrRoleAboveTheCaller_isRefused() throws Exception {
    as(
            manager,
            post(INVITATIONS).content(invite(staffEmail.toUpperCase(Locale.ROOT), "Sam", "STAFF")))
        .andExpect(status().isConflict())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("USER_ALREADY_EXISTS"));
    for (String role : List.of("OWNER", "CUSTOMER")) {
      as(manager, post(INVITATIONS).content(invite(TestData.email(), "New", role)))
          .andExpect(status().isForbidden())
          .andExpect(matchesContract())
          .andExpect(jsonPath("$.code").value("ROLE_CHANGE_NOT_ALLOWED"));
    }
  }

  @Test
  void changeRole_replacesTheStaffRoleAndEndsSessions() throws Exception {
    login(staffEmail, ACCOUNT_PASSWORD).andExpect(status().isOk());

    as(owner, put(rolePath(staff.getId())).content("{\"role\": \"MANAGER\"}"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.roles.length()").value(1))
        .andExpect(jsonPath("$.roles[0]").value("MANAGER"));

    assertThat(auditActions("%s:MANAGER".formatted(staff.getId()))).containsExactly("ROLE_GRANTED");
    assertThat(auditActions("%s:STAFF".formatted(staff.getId()))).containsExactly("ROLE_REVOKED");
    assertThat(liveSessions(staff.getId())).isZero();
  }

  @Test
  void changeRole_ofAccountThatNeverConfirmedItsEmail_isRefused() throws Exception {
    User squatted = saveUnverifiedCustomer(TestData.email());

    as(owner, put(rolePath(squatted.getId())).content("{\"role\": \"MANAGER\"}"))
        .andExpect(status().isConflict())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("STAFF_EMAIL_NOT_VERIFIED"));
    assertThat(asTenant(() -> users.findWithRolesById(squatted.getId())).orElseThrow().getRoles())
        .containsExactly(Role.CUSTOMER);
  }

  @Test
  void invite_addressOfUnconfirmedCustomer_takesTheAccountOverForTheInvitedPerson()
      throws Exception {
    String email = TestData.email();
    User squatted = saveUnverifiedCustomer(email);
    login(email, ACCOUNT_PASSWORD).andExpect(status().isOk());
    assertThat(liveSessions(squatted.getId())).isOne();
    String chosenPassword = TestData.password();

    as(owner, post(INVITATIONS).content(invite(email, "Nina", "MANAGER")))
        .andExpect(status().isCreated())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.id").value(squatted.getId().toString()))
        .andExpect(jsonPath("$.name").value("Nina"))
        .andExpect(jsonPath("$.emailVerified").value(false));

    assertThat(liveSessions(squatted.getId())).isZero();
    login(email, ACCOUNT_PASSWORD).andExpect(status().isUnauthorized());
    String mail = text(new Mailbox(SMTP).await("You're invited to join the team", email));
    reset(Mailbox.find(TOKEN_PARAM, mail), chosenPassword).andExpect(status().isNoContent());
    login(email, chosenPassword).andExpect(status().isOk());
    assertThat(asTenant(() -> users.findWithRolesById(squatted.getId())).orElseThrow().getRoles())
        .containsExactlyInAnyOrder(Role.CUSTOMER, Role.MANAGER);
    assertThat(auditActions(squatted.getId().toString()))
        .contains("UNVERIFIED_ACCOUNT_CLAIMED", "USER_INVITED");
  }

  @Test
  void invite_addressOfUnconfirmedCustomerWithSavedAddress_isRefused() throws Exception {
    String email = TestData.email();
    User squatted = saveUnverifiedCustomer(email);
    JdbcClient.create(dataSource)
        .sql(
            """
            insert into customer_addresses
              (id, tenant_id, user_id, line1, city, region, postal_code, country_code)
            values (?, ?, ?, '1 Main St', 'Springfield', 'IL', '62701', 'US')
            """)
        .params(UUID.randomUUID(), tenant.getId(), squatted.getId())
        .update();

    as(owner, post(INVITATIONS).content(invite(email, "Nina", "MANAGER")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("USER_ALREADY_EXISTS"));
    login(email, ACCOUNT_PASSWORD).andExpect(status().isOk());
  }

  @Test
  void invite_addressOfConfirmedCustomer_isRefused() throws Exception {
    as(owner, post(INVITATIONS).content(invite(customerEmail, "Cara", "STAFF")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("USER_ALREADY_EXISTS"));
    login(customerEmail, ACCOUNT_PASSWORD).andExpect(status().isOk());
  }

  @Test
  void changeRole_aboveTheCallerOrOnThemselves_isRefused() throws Exception {
    as(manager, put(rolePath(staff.getId())).content("{\"role\": \"OWNER\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ROLE_CHANGE_NOT_ALLOWED"));
    as(manager, put(rolePath(owner.getId())).content("{\"role\": \"STAFF\"}"))
        .andExpect(status().isForbidden());
    as(owner, put(rolePath(owner.getId())).content("{\"role\": \"STAFF\"}"))
        .andExpect(status().isForbidden());
  }

  @Test
  void changeRole_ofAnotherOwner_isAllowedWhileOneStays() throws Exception {
    User second = save(TestData.email(), "Otto Owner", Role.OWNER);

    as(owner, put(rolePath(second.getId())).content("{\"role\": \"MANAGER\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.roles[0]").value("MANAGER"));
  }

  @Test
  void status_disableStopsSignInAndEnableRestoresIt() throws Exception {
    as(owner, put(statusPath(customer.getId())).content(disabled()))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.status").value("DISABLED"));
    login(customerEmail, ACCOUNT_PASSWORD).andExpect(status().isUnauthorized());

    as(owner, put(statusPath(customer.getId())).content(ACTIVE)).andExpect(status().isOk());
    login(customerEmail, ACCOUNT_PASSWORD).andExpect(status().isOk());
    assertThat(auditActions(customer.getId().toString()))
        .filteredOn(action -> action.startsWith("USER_"))
        .containsExactly("USER_DISABLED", "USER_ENABLED");
  }

  @Test
  void status_onOwnerByManagerOrOnThemselves_isRefused() throws Exception {
    as(manager, put(statusPath(owner.getId())).content(disabled()))
        .andExpect(status().isForbidden());
    as(manager, put(statusPath(manager.getId())).content(disabled()))
        .andExpect(status().isForbidden());
  }

  @Test
  void caller_demotedSinceTheTokenWasIssued_isRefusedAtOnce() throws Exception {
    String token = tokenOf(manager);
    as(owner, put(statusPath(manager.getId())).content(disabled())).andExpect(status().isOk());

    mvc.perform(authorized(put(statusPath(staff.getId())).content(disabled()), token))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ROLE_CHANGE_NOT_ALLOWED"));
  }

  @Test
  void caller_demotedToStaffSinceTheTokenWasIssued_isRefusedOnInviteAndList() throws Exception {
    String token = tokenOf(manager);
    as(owner, put(rolePath(manager.getId())).content("{\"role\": \"STAFF\"}"))
        .andExpect(status().isOk());

    mvc.perform(
            authorized(post(INVITATIONS).content(invite(TestData.email(), "New", "STAFF")), token))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ROLE_CHANGE_NOT_ALLOWED"));
    mvc.perform(authorized(get(USERS), token))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ROLE_CHANGE_NOT_ALLOWED"));
  }

  @Test
  void caller_disabledSinceTheTokenWasIssued_isRefusedOnListAndGet() throws Exception {
    String token = tokenOf(manager);
    as(owner, put(statusPath(manager.getId())).content(disabled())).andExpect(status().isOk());

    mvc.perform(authorized(get(USERS), token))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ROLE_CHANGE_NOT_ALLOWED"));
    mvc.perform(authorized(get(userPath(staff.getId())), token))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ROLE_CHANGE_NOT_ALLOWED"));
  }

  @Test
  void disabledOwner_canBeDemoted_whileOneActiveOwnerStays() throws Exception {
    User second = save(TestData.email(), "Otto Owner", Role.OWNER);
    as(owner, put(statusPath(second.getId())).content(disabled())).andExpect(status().isOk());

    as(owner, put(rolePath(second.getId())).content("{\"role\": \"STAFF\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.roles[0]").value("STAFF"));
  }

  @Test
  void owners_demotingEachOtherAtOnce_keepOneActiveOwner() throws Exception {
    User second = save(TestData.email(), "Otto Owner", Role.OWNER);
    CountDownLatch passed = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      // The first demotion holds its transaction open after passing the last-owner guard.
      final Future<User> first =
          pool.submit(() ->
              asTenant(() ->
                  transaction.execute(status -> {
                    User demoted =
                        staffManagement.changeRole(owner.getId(), second.getId(), Role.MANAGER);
                    passed.countDown();
                    awaitQuietly(release);
                    return demoted;
                  })));
      assertThat(passed.await(30, TimeUnit.SECONDS)).isTrue();
      // The second one, the other way round, must wait on the owners' lock, then count again.
      final Future<User> reverse =
          pool.submit(() ->
              asTenant(
                  () -> staffManagement.changeRole(second.getId(), owner.getId(), Role.MANAGER)));
      awaitLockWaiter();
      release.countDown();

      assertThat(first.get(30, TimeUnit.SECONDS).getStaffRole()).contains(Role.MANAGER);
      assertThatThrownBy(() -> reverse.get(30, TimeUnit.SECONDS))
          .isInstanceOf(ExecutionException.class)
          .cause()
          .isInstanceOf(DomainException.class)
          .extracting(e -> ((DomainException) e).code())
          .isEqualTo(IdentityErrorCode.LAST_OWNER);
      assertThat(
              asTenant(() -> users.findWithRolesById(owner.getId())).orElseThrow().getStaffRole())
          .contains(Role.OWNER);
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
  }

  @Test
  void unknownUser_isNotFound() throws Exception {
    UUID unknown = UUID.randomUUID();
    as(manager, get(userPath(unknown)))
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
    as(manager, put(rolePath(unknown)).content("{\"role\": \"STAFF\"}"))
        .andExpect(status().isNotFound());
  }

  /** Opens a location as the owner. */
  private UUID location(String slug) throws Exception {
    String body =
        """
        {"slug": "%s", "name": "%s",
         "address": {"line1": "1 Main St", "city": "Austin", "region": "TX",
                     "postalCode": "78701", "countryCode": "US"},
         "phone": "+15125550123", "timeZone": "America/Chicago",
         "currency": "USD", "orderPrefix": "M-"}
        """
            .formatted(slug, slug);
    return UUID.fromString(
        id(
            as(owner, post("/api/v1/admin/locations").content(body))
                .andExpect(status().isCreated())));
  }

  private void assign(User user, UUID locationId) {
    TestStaff.assign(JdbcClient.create(dataSource), tenant.getId(), user.getId(), locationId);
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await(30, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** Waits until another session waits on a row lock in the users table. */
  private void awaitLockWaiter() throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
    while (System.nanoTime() < deadline) {
      long waiting =
          JdbcClient.create(dataSource)
              .sql(
                  """
                  select count(*) from pg_stat_activity
                  where wait_event_type = 'Lock' and pid <> pg_backend_pid()
                    and lower(query) like '%users%'
                  """)
              .query(Long.class)
              .single();
      if (waiting > 0) {
        return;
      }
      Thread.sleep(20);
    }
    throw new AssertionError("The second owner change never waited on the owners' lock");
  }

  private ResultActions as(User caller, MockHttpServletRequestBuilder request) throws Exception {
    return mvc.perform(authorized(request, tokenOf(caller)));
  }

  private MockHttpServletRequestBuilder authorized(
      MockHttpServletRequestBuilder request, String token) {
    return request
        .header("X-Tenant", tenant.getSlug())
        .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token))
        .contentType(MediaType.APPLICATION_JSON)
        .with(csrf());
  }

  private String tokenOf(User caller) {
    List<String> roles = caller.getRoles().stream().map(Role::name).toList();
    TokenAudience audience =
        caller.getStaffRole().isPresent() ? TokenAudience.STAFF : TokenAudience.CUSTOMER;
    return tokens.issueForTenant(audience, caller.getId(), tenant.getId(), roles, true).value();
  }

  private ResultActions login(String email, String password) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/login")
            .with(csrf())
            .header("X-Tenant", tenant.getSlug())
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("email", email, "password", password))));
  }

  private ResultActions reset(String token, String password) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/password/reset")
            .with(csrf())
            .header("X-Tenant", tenant.getSlug())
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("token", token, "password", password))));
  }

  private String id(ResultActions result) throws Exception {
    return json.readTree(result.andReturn().getResponse().getContentAsString())
        .get("id")
        .asString();
  }

  /** Saves an account in use, whose owner confirmed the email. */
  private User save(String email, String name, Role role) {
    return asTenant(() -> {
      User user = new User(email, passwordEncoder.encode(ACCOUNT_PASSWORD), name, role);
      user.markEmailVerified(Instant.now());
      return users.saveAndFlush(user);
    });
  }

  /** Saves a customer account whose owner never confirmed the email, as anyone can sign up. */
  private User saveUnverifiedCustomer(String email) {
    return asTenant(() ->
        users.saveAndFlush(
            new User(email, passwordEncoder.encode(ACCOUNT_PASSWORD), "Squatter", Role.CUSTOMER)));
  }

  @SuppressWarnings("try")
  private <T> T asTenant(Supplier<T> work) {
    try (TenantContext.Scope scope = TenantContext.open(tenant.getId())) {
      return work.get();
    }
  }

  private List<String> auditActions(String target) {
    return JdbcClient.create(dataSource)
        .sql("select action from audit_events where target_id = :id order by created_at, id")
        .param("id", target)
        .query(String.class)
        .list();
  }

  private long liveSessions(UUID userId) {
    return JdbcClient.create(dataSource)
        .sql("select count(*) from refresh_tokens where user_id = ? and revoked_at is null")
        .param(userId)
        .query(Long.class)
        .single();
  }

  private String invite(String email, String name, String role) {
    return json.writeValueAsString(Map.of("email", email, "name", name, "role", role));
  }

  private static String userPath(Object id) {
    return "%s/%s".formatted(USERS, id);
  }

  private static String rolePath(Object id) {
    return "%s/%s/role".formatted(USERS, id);
  }

  private static String statusPath(Object id) {
    return "%s/%s/status".formatted(USERS, id);
  }

  private static String disabled() {
    return "{\"status\": \"DISABLED\"}";
  }
}
