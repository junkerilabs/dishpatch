package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.UnverifiedAccountRows;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.ratelimit.InMemoryBuckets;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

/** The guard rails of staff management that the HTTP tests cannot reach. */
class StaffManagementTest {

  private static final int DAILY_INVITATIONS = 5;

  private final UserRepository users = mock(UserRepository.class);
  private final PasswordEncoder encoder = mock(PasswordEncoder.class);
  private final AccountEmails emails = mock(AccountEmails.class);
  private final StaffManagement staff =
      new StaffManagement(
          users,
          new InvitationProperties(
              URI.create("https://shop.test/invite"), Duration.ofDays(7), DAILY_INVITATIONS, 3),
          emails,
          encoder,
          mock(ApplicationEventPublisher.class),
          Clock.systemUTC(),
          mock(UnverifiedAccountRows.class),
          mock(ManagedLocations.class),
          mock(StaffAuthenticators.class),
          new InMemoryBuckets(Duration.ofDays(1)),
          mock(Employees.class));

  private TenantContext.Scope tenant;

  @BeforeEach
  void bindTenant() {
    tenant = TenantContext.open(UUID.randomUUID());
  }

  @AfterEach
  void releaseTenant() {
    tenant.close();
  }

  @Test
  void demotingOrDisablingAnActiveOwner_locksTheOwnersBeforeCounting() {
    User caller = user(Role.OWNER);
    User owner = user(Role.OWNER);
    given(users.countActiveOwners()).willReturn(2L);
    given(users.saveAndFlush(any())).willAnswer(call -> call.getArgument(0));

    staff.changeRole(caller.getId(), owner.getId(), Role.MANAGER);
    owner.changeStaffRole(Role.OWNER);
    staff.changeStatus(caller.getId(), owner.getId(), UserStatus.DISABLED);

    InOrder order = inOrder(users);
    for (int change = 0; change < 2; change++) {
      order.verify(users).lockActiveOwners();
      order.verify(users).countActiveOwners();
    }
  }

  @Test
  void disabledOwner_canBeChangedWithoutTheOwnerLock() {
    User owner = user(Role.OWNER);
    owner.disable();
    given(users.saveAndFlush(any())).willAnswer(call -> call.getArgument(0));
    User caller = user(Role.OWNER);

    assertThat(staff.changeRole(caller.getId(), owner.getId(), Role.STAFF).getStaffRole())
        .contains(Role.STAFF);
    verify(users, never()).lockActiveOwners();
    verify(users, never()).countActiveOwners();
  }

  @Test
  void callerWhoIsStaffCustomerOrUnknown_isRefused() {
    User staffMember = user(Role.STAFF);
    User customer = user(Role.CUSTOMER);
    User target = user(Role.STAFF);

    for (UUID caller : List.of(staffMember.getId(), customer.getId(), UUID.randomUUID())) {
      assertThatThrownBy(() -> staff.changeRole(caller, target.getId(), Role.STAFF))
          .satisfies(e -> assertCode(e, IdentityErrorCode.ROLE_CHANGE_NOT_ALLOWED));
      assertThatThrownBy(() -> staff.get(caller, target.getId()))
          .satisfies(e -> assertCode(e, IdentityErrorCode.ROLE_CHANGE_NOT_ALLOWED));
    }
  }

  @Test
  void invite_racingAnotherInviteForTheSameEmail_isAlreadyExists() {
    final User caller = user(Role.OWNER);
    String email = TestData.email();
    given(users.findByEmail(email)).willReturn(Optional.empty());
    given(encoder.encode(any())).willReturn("{noop}x");
    given(users.saveAndFlush(any()))
        .willThrow(
            new DataIntegrityViolationException(
                "duplicate key value violates unique constraint \"uq_users_tenant_id_email\""));

    try (TenantContext.Scope ignored = TenantContext.open(UUID.randomUUID())) {
      assertThatThrownBy(() -> staff.invite(caller.getId(), email, "New", Role.STAFF))
          .satisfies(e -> assertCode(e, IdentityErrorCode.USER_ALREADY_EXISTS));
    }
  }

  @Test
  void owners_withAnotherActiveOwner_canBeDisabledOrKeptOwner() {
    User caller = user(Role.OWNER);
    User owner = user(Role.OWNER);
    given(users.countActiveOwners()).willReturn(2L);
    given(users.saveAndFlush(any())).willAnswer(call -> call.getArgument(0));

    assertThat(staff.changeRole(caller.getId(), owner.getId(), Role.OWNER).getStaffRole())
        .contains(Role.OWNER);
    assertThat(staff.changeStatus(caller.getId(), owner.getId(), UserStatus.DISABLED).getStatus())
        .isEqualTo(UserStatus.DISABLED);
  }

  @Test
  void changeRole_ofAccountThatNeverConfirmedItsEmail_isRefused() {
    User caller = user(Role.OWNER);
    User squatted = unverified(Role.CUSTOMER);

    assertThatThrownBy(() -> staff.changeRole(caller.getId(), squatted.getId(), Role.MANAGER))
        .satisfies(e -> assertCode(e, IdentityErrorCode.STAFF_EMAIL_NOT_VERIFIED));
    assertThat(squatted.getStaffRole()).isEmpty();
    verify(users, never()).saveAndFlush(any());
  }

  @Test
  void changeRole_ofPendingInvitation_isAllowedBeforeTheEmailIsConfirmed() {
    User caller = user(Role.OWNER);
    User invited = unverified(Role.STAFF);
    invited.markInvited(Instant.now());
    given(users.saveAndFlush(any())).willAnswer(call -> call.getArgument(0));

    assertThat(staff.changeRole(caller.getId(), invited.getId(), Role.MANAGER).getStaffRole())
        .contains(Role.MANAGER);
  }

  @Test
  void invite_addressOfUnconfirmedCustomer_takesTheAccountOverForTheInvitation() {
    User caller = user(Role.OWNER);
    User squatted = unverified(Role.CUSTOMER);
    String oldHash = squatted.getPasswordHash();
    given(users.findByEmail(squatted.getEmail())).willReturn(Optional.of(squatted));
    given(encoder.encode(any())).willReturn("{noop}unusable");
    given(users.saveAndFlush(any())).willAnswer(call -> call.getArgument(0));

    String name = TestData.fullName();
    User invited =
        staff.invite(caller.getId(), squatted.getEmail(), " %s ".formatted(name), Role.STAFF);

    assertThat(invited).isSameAs(squatted);
    assertThat(invited.getPasswordHash()).isNotEqualTo(oldHash);
    assertThat(invited.getName()).isEqualTo(name);
    assertThat(invited.getInvitedAt()).isPresent();
    assertThat(invited.getRoles()).containsExactlyInAnyOrder(Role.CUSTOMER, Role.STAFF);
    verify(emails).scheduleInvitation(any(), any());
  }

  @Test
  void invite_ofUnconfirmedCustomers_takesFromTheSameDailyLimitAsNewInvitations() {
    User caller = user(Role.OWNER);
    given(encoder.encode(any())).willReturn("{noop}unusable");
    given(users.saveAndFlush(any())).willAnswer(call -> call.getArgument(0));
    for (int i = 0; i < DAILY_INVITATIONS; i++) {
      staff.invite(caller.getId(), unconfirmedCustomer(), "N", Role.STAFF);
    }

    String oneMore = unconfirmedCustomer();
    assertThatThrownBy(() -> staff.invite(caller.getId(), oneMore, "N", Role.STAFF))
        .isInstanceOf(DomainException.class);
    verify(emails, times(DAILY_INVITATIONS)).scheduleInvitation(any(), any());
  }

  @Test
  void invite_addressOfConfirmedAccountOrOfStaff_isAlreadyExists() {
    User caller = user(Role.OWNER);
    for (User existing : List.of(user(Role.CUSTOMER), unverified(Role.STAFF))) {
      given(users.findByEmail(existing.getEmail())).willReturn(Optional.of(existing));

      assertThatThrownBy(() -> staff.invite(caller.getId(), existing.getEmail(), "N", Role.STAFF))
          .satisfies(e -> assertCode(e, IdentityErrorCode.USER_ALREADY_EXISTS));
    }
    verify(emails, never()).scheduleInvitation(any(), any());
  }

  private String unconfirmedCustomer() {
    User customer = unverified(Role.CUSTOMER);
    given(users.findByEmail(customer.getEmail())).willReturn(Optional.of(customer));
    return customer.getEmail();
  }

  private User user(Role role) {
    User user = unverified(role);
    user.markEmailVerified(Instant.now());
    return user;
  }

  private User unverified(Role role) {
    User user = new User(TestData.email(), "{noop}x", "U", role);
    UUID id = UUID.randomUUID();
    ReflectionTestUtils.setField(user, "id", id);
    given(users.findWithRolesById(id)).willReturn(Optional.of(user));
    return user;
  }

  private static void assertCode(Throwable e, IdentityErrorCode code) {
    assertThat(e).isInstanceOf(DomainException.class);
    assertThat(((DomainException) e).code()).isEqualTo(code);
  }
}
