package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

/** The guard rails of staff management that the HTTP tests cannot reach. */
class StaffManagementTest {

  private final UserRepository users = mock(UserRepository.class);
  private final PasswordEncoder encoder = mock(PasswordEncoder.class);
  private final StaffManagement staff =
      new StaffManagement(
          users,
          mock(AccountEmails.class),
          encoder,
          mock(ApplicationEventPublisher.class),
          Clock.systemUTC());

  @Test
  void demotingTheOnlyActiveOwner_isRefused() {
    User caller = user(Role.OWNER);
    User owner = user(Role.OWNER);
    given(users.countActiveOwners()).willReturn(1L);

    assertThatThrownBy(() -> staff.changeRole(caller.getId(), owner.getId(), Role.MANAGER))
        .satisfies(e -> assertCode(e, IdentityErrorCode.LAST_OWNER));
    assertThatThrownBy(() -> staff.changeStatus(caller.getId(), owner.getId(), UserStatus.DISABLED))
        .satisfies(e -> assertCode(e, IdentityErrorCode.LAST_OWNER));
  }

  @Test
  void disabledOwner_canBeChangedWhatever_theCount() {
    User owner = user(Role.OWNER);
    owner.disable();
    given(users.countActiveOwners()).willReturn(1L);
    given(users.saveAndFlush(any())).willAnswer(call -> call.getArgument(0));
    User caller = user(Role.OWNER);

    assertThat(staff.changeRole(caller.getId(), owner.getId(), Role.STAFF).getStaffRole())
        .contains(Role.STAFF);
  }

  @Test
  void callerWhoIsCustomerOrUnknown_isRefused() {
    User customer = user(Role.CUSTOMER);
    User target = user(Role.STAFF);

    assertThatThrownBy(() -> staff.changeRole(customer.getId(), target.getId(), Role.STAFF))
        .satisfies(e -> assertCode(e, IdentityErrorCode.ROLE_CHANGE_NOT_ALLOWED));
    assertThatThrownBy(() -> staff.changeRole(UUID.randomUUID(), target.getId(), Role.STAFF))
        .satisfies(e -> assertCode(e, IdentityErrorCode.ROLE_CHANGE_NOT_ALLOWED));
  }

  @Test
  void invite_racingAnotherInviteForTheSameEmail_isAlreadyExists() {
    User caller = user(Role.OWNER);
    given(users.findByEmail("new@example.com")).willReturn(Optional.empty());
    given(encoder.encode(any())).willReturn("{noop}x");
    given(users.saveAndFlush(any()))
        .willThrow(
            new DataIntegrityViolationException(
                "duplicate key value violates unique constraint \"uq_users_tenant_id_email\""));

    assertThatThrownBy(() -> staff.invite(caller.getId(), "new@example.com", "New", Role.STAFF))
        .satisfies(e -> assertCode(e, IdentityErrorCode.USER_ALREADY_EXISTS));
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

  private User user(Role role) {
    User user = new User(UUID.randomUUID() + "@example.com", "{noop}x", "U", role);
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
