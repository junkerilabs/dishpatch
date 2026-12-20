package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserLocation;
import dev.manish.dishpatch.identity.infrastructure.UserLocationRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Owners give staff members and managers their locations (KAN-77) against the real schema: who may
 * get one, the audit trail, and that one restaurant never sees or changes another's.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class StaffLocationsIT {

  private static final String HASH =
      "{bcrypt}$2a$12$abcdefghijklmnopqrstuuabcdefghijklmnopqrstuvwxyz01234";

  @Autowired private StaffLocations staffLocations;
  @Autowired private UserRepository users;
  @Autowired private UserLocationRepository assignments;
  @Autowired private LocationRepository locations;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;

  private TwoTenants tenants;

  @BeforeEach
  void createTenants() {
    tenants = TwoTenants.create(tenantRepository, "staff-locations-" + UUID.randomUUID());
  }

  @Test
  void assign_staffMember_addsTheLocationOnce_andAuditsIt() {
    UUID staff = saveUser(owner(), "Bea", Role.STAFF);
    UUID location = saveLocation(owner(), "main");

    as(
        owner(),
        () -> {
          staffLocations.assign(staff, location);
          staffLocations.assign(staff, location);
          return null;
        });

    assertThat(as(owner(), () -> staffLocations.of(staff))).containsExactly(location);
    assertThat(auditActions(staff, location)).containsExactly(StaffLocations.ASSIGNED);
  }

  @Test
  void assign_manager_toTwoLocations_listsBoth() {
    UUID manager = saveUser(owner(), "Mo", Role.MANAGER);
    UUID main = saveLocation(owner(), "main");
    UUID airport = saveLocation(owner(), "airport");

    as(
        owner(),
        () -> {
          staffLocations.assign(manager, main);
          staffLocations.assign(manager, airport);
          return null;
        });

    assertThat(as(owner(), () -> staffLocations.locationsOf(manager)))
        .containsExactlyInAnyOrder(main, airport);
  }

  @Test
  void assign_ownerOrCustomer_isRefused() {
    UUID location = saveLocation(owner(), "main");
    UUID ownerUser = saveUser(owner(), "Olu", Role.OWNER);
    UUID customer = saveUser(owner(), "Cy", Role.CUSTOMER);

    for (UUID user : List.of(ownerUser, customer)) {
      assertThatThrownBy(() ->
              as(
                  owner(),
                  () -> {
                    staffLocations.assign(user, location);
                    return null;
                  }))
          .isInstanceOfSatisfying(
              DomainException.class,
              e -> assertThat(e.code()).isEqualTo(IdentityErrorCode.NOT_LOCATION_STAFF));
    }
    assertThat(as(owner(), () -> staffLocations.of(ownerUser))).isEmpty();
  }

  @Test
  void assign_unknownOrOtherTenantsUserOrLocation_isNotFound() {
    UUID staff = saveUser(owner(), "Bea", Role.STAFF);
    UUID location = saveLocation(owner(), "main");
    UUID otherStaff = saveUser(other(), "Bo", Role.STAFF);
    final UUID otherLocation = saveLocation(other(), "main");

    assertNotFound(() -> staffLocations.assign(UUID.randomUUID(), location));
    assertNotFound(() -> staffLocations.assign(otherStaff, location));
    assertNotFound(() -> staffLocations.assign(staff, UUID.randomUUID()));
    assertNotFound(() -> staffLocations.assign(staff, otherLocation));
    assertNotFound(() -> staffLocations.membersOf(otherLocation, PageRequest.of(0, 10)));
    assertNotFound(() -> staffLocations.locationsOf(otherStaff));
  }

  @Test
  void unassign_removesTheLocation_andAuditsIt_andIgnoresOneTheUserLacks() {
    UUID staff = saveUser(owner(), "Bea", Role.STAFF);
    UUID location = saveLocation(owner(), "main");
    as(
        owner(),
        () -> {
          staffLocations.assign(staff, location);
          staffLocations.unassign(staff, location);
          staffLocations.unassign(staff, location);
          return null;
        });

    assertThat(as(owner(), () -> staffLocations.of(staff))).isEmpty();
    assertThat(auditActions(staff, location))
        .containsExactly(StaffLocations.ASSIGNED, StaffLocations.UNASSIGNED);
  }

  @Test
  void membersOf_pagesThePeopleByName() {
    UUID location = saveLocation(owner(), "main");
    UUID zed = saveUser(owner(), "Zed", Role.STAFF);
    UUID amy = saveUser(owner(), "Amy", Role.MANAGER);
    UUID elsewhere = saveUser(owner(), "Kim", Role.STAFF);
    UUID airport = saveLocation(owner(), "airport");
    as(
        owner(),
        () -> {
          staffLocations.assign(zed, location);
          staffLocations.assign(amy, location);
          staffLocations.assign(elsewhere, airport);
          return null;
        });

    Page<StaffLocations.Member> first =
        as(owner(), () -> staffLocations.membersOf(location, PageRequest.of(0, 1)));

    assertThat(first.getTotalElements()).isEqualTo(2);
    assertThat(first.getContent())
        .extracting(StaffLocations.Member::userId, StaffLocations.Member::name)
        .containsExactly(tuple(amy, "Amy"));
    assertThat(
            as(owner(), () -> staffLocations.membersOf(location, PageRequest.of(1, 1)))
                .getContent())
        .extracting(StaffLocations.Member::userId)
        .containsExactly(zed);
  }

  @Test
  void otherTenant_seesNoneOfTheAssignments() {
    UUID staff = saveUser(owner(), "Bea", Role.STAFF);
    UUID location = saveLocation(owner(), "main");
    as(
        owner(),
        () -> {
          staffLocations.assign(staff, location);
          return null;
        });

    assertThat(as(other(), () -> staffLocations.of(staff))).isEmpty();
  }

  @Test
  void sameAssignmentTwice_isRefusedByTheDatabase() {
    UUID staff = saveUser(owner(), "Bea", Role.STAFF);
    UUID location = saveLocation(owner(), "main");
    inTransaction(owner(), () -> assignments.saveAndFlush(new UserLocation(staff, location)));

    assertThatThrownBy(() ->
            inTransaction(
                owner(), () -> assignments.saveAndFlush(new UserLocation(staff, location))))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  private void assertNotFound(Runnable call) {
    assertThatThrownBy(() ->
            as(
                owner(),
                () -> {
                  call.run();
                  return null;
                }))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
  }

  private List<String> auditActions(UUID user, UUID location) {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select action from audit_events where tenant_id = ? and target_type = ?
            and target_id = ? order by created_at, id\
            """)
        .params(owner().getId(), StaffLocations.TARGET_TYPE, user + "/" + location)
        .query(String.class)
        .list();
  }

  private UUID saveUser(Tenant tenant, String name, Role role) {
    String email = TestData.email();
    return inTransaction(tenant, () -> users.save(new User(email, HASH, name, role)).getId());
  }

  private UUID saveLocation(Tenant tenant, String slug) {
    return inTransaction(
        tenant,
        () ->
            locations
                .save(
                    new Location(
                        slug,
                        "Main Street",
                        new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
                        "+12125550123",
                        ZoneId.of("America/New_York"),
                        Currency.getInstance("USD"),
                        "MS-"))
                .getId());
  }

  private <T> T inTransaction(Tenant tenant, Supplier<T> work) {
    return as(tenant, () -> transaction.execute(status -> work.get()));
  }

  private static <T> T as(Tenant tenant, Supplier<T> work) {
    return TwoTenants.as(tenant, work);
  }

  private Tenant owner() {
    return tenants.owner();
  }

  private Tenant other() {
    return tenants.other();
  }
}
