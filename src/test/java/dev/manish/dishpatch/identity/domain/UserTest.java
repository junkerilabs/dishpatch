package dev.manish.dishpatch.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.support.TestData;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class UserTest {

  private final String email = TestData.email();

  @Test
  void newUser_isActiveWithNoFailedSignIns() {
    User user = new User(" " + email.toUpperCase(Locale.ROOT) + " ", "hash", "Ada", Role.CUSTOMER);

    assertThat(user.getEmail()).isEqualTo(email);
    assertThat(user.getFailedLoginCount()).isZero();
    assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
  }

  @Test
  void employeeWithoutEmail_isInvitedAndTakenBack() {
    User user = User.withoutEmail("{noop}x", "Ana");
    final Instant when = Instant.parse("2027-01-01T12:00:00Z");

    assertThat(user.getRoles()).containsExactly(Role.STAFF);
    assertThat(user.mayHoldStaffRole()).isFalse();
    assertThatThrownBy(user::getEmail).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(user::withdrawInvitation).isInstanceOf(IllegalStateException.class);

    user.inviteAt(email.toUpperCase(Locale.ROOT), when);
    user.changeStaffRole(Role.MANAGER);

    assertThat(user.findEmail()).contains(email);
    assertThat(user.getInvitedAt()).contains(when);
    assertThatThrownBy(() -> user.inviteAt(email, when)).isInstanceOf(IllegalStateException.class);

    user.withdrawInvitation();

    assertThat(user.findEmail()).isEmpty();
    assertThat(user.getInvitedAt()).isEmpty();
    assertThat(user.getRoles()).containsExactly(Role.STAFF);
  }

  @Test
  void rename_changesTheName() {
    User user = new User(email, "{noop}x", "Ana", Role.CUSTOMER);

    user.rename("Ana Lima");

    assertThat(user.getName()).isEqualTo("Ana Lima");
  }

  @Test
  void rename_refusesBlankName() {
    User user = new User(email, "{noop}x", "Ana", Role.CUSTOMER);

    assertThatThrownBy(() -> user.rename(" \t")).isInstanceOf(IllegalArgumentException.class);
    assertThat(user.getName()).isEqualTo("Ana");
  }

  @Test
  void revoke_removesOnlyThatRoleAndIgnoresRolesNotHeld() {
    User user = new User(email, "{noop}x", "Ana", Role.CUSTOMER);
    user.grant(Role.STAFF);

    user.revoke(Role.CUSTOMER);
    user.revoke(Role.CUSTOMER);

    assertThat(user.getRoles()).containsExactly(Role.STAFF);
  }

  @Test
  void changesBeforeTheFirstSave_recordNoEvents() {
    User user = new User(email, "{noop}x", "Ana", Role.CUSTOMER);
    Instant verifiedAt = Instant.parse("2027-01-01T12:00:00Z");
    String newEmail = TestData.email();

    user.grant(Role.STAFF);
    user.changePassword("{noop}y");
    user.changeEmail(" " + newEmail.toUpperCase(Locale.ROOT) + " ", verifiedAt);

    assertThat(user.getPasswordHash()).isEqualTo("{noop}y");
    assertThat(user.getEmail()).isEqualTo(newEmail);
    assertThat(user.getEmailVerifiedAt()).contains(verifiedAt);
    assertThat(user.domainEvents()).isEmpty();
  }

  @Test
  void disable_alreadyDisabled_changesNothing() {
    User user = new User(email, "{noop}x", "Ana", Role.CUSTOMER);

    user.disable();
    user.disable();

    assertThat(user.getStatus()).isEqualTo(UserStatus.DISABLED);
    assertThat(user.domainEvents()).isEmpty();
  }

  @Test
  void changeStaffRole_keepsTheCustomerRoleAndLeavesOneStaffRole() {
    User user = new User(email, "{noop}x", "A", Role.CUSTOMER);
    user.grant(Role.STAFF);

    user.changeStaffRole(Role.OWNER);

    assertThat(user.getRoles()).containsExactlyInAnyOrder(Role.CUSTOMER, Role.OWNER);
    assertThat(user.getStaffRole()).contains(Role.OWNER);
    assertThatThrownBy(() -> user.changeStaffRole(Role.CUSTOMER))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void enable_afterDisable_letsTheUserInAndIsAudited() {
    User user = new User(email, "{noop}x", "A", Role.STAFF);
    ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
    user.disable();

    user.enable();
    user.enable();

    assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
    assertThat(user.domainEvents())
        .filteredOn(AuditEvent.class::isInstance)
        .extracting(event -> ((AuditEvent) event).action())
        .containsExactly("USER_DISABLED", "USER_ENABLED");
  }

  @Test
  void enable_beforeTheFirstSave_recordsNothing() {
    User user = new User(email, "{noop}x", "A", Role.STAFF);
    user.disable();
    user.enable();

    assertThat(user.domainEvents()).isEmpty();
    assertThat(new User(TestData.email(), "{noop}x", "B", Role.CUSTOMER).getStaffRole()).isEmpty();
  }

  @Test
  void role_coversItselfAndTheRolesBelow() {
    assertThat(Role.OWNER.covers(Role.MANAGER)).isTrue();
    assertThat(Role.MANAGER.covers(Role.MANAGER)).isTrue();
    assertThat(Role.STAFF.covers(Role.MANAGER)).isFalse();
    assertThat(Role.CUSTOMER.isStaff()).isFalse();
  }

  @Test
  void invitation_isPendingUntilPasswordIsChosen() {
    User user = new User(email, "{noop}unusable", TestData.fullName(), Role.STAFF);
    user.markInvited(Instant.parse("2026-12-20T12:00:00Z"));

    assertThat(user.getInvitedAt()).contains(Instant.parse("2026-12-20T12:00:00Z"));
    user.changePassword("{noop}chosen");
    assertThat(user.getInvitedAt()).isEmpty();
  }

  @Test
  void changePhone_isAuditedOnlyWhenItChanges() {
    User user = saved(Role.CUSTOMER);

    user.changePhone("+14155550100");
    user.changePhone("+14155550100");

    assertThat(user.getPhone()).contains("+14155550100");
    assertThat(user.domainEvents()).hasSize(1);
  }

  @Test
  void erase_leavesNothingThatSaysWhoItWas() {
    User user = saved(Role.CUSTOMER);
    user.changePhone("+14155550100");
    CustomerIdentity customer = new CustomerIdentity(user.getId(), email);

    user.erase(customer, "{noop}unusable", Instant.parse("2027-01-01T12:00:00Z"));

    assertThat(user.getEmail()).isEqualTo(customer.erasedEmail()).endsWith(".invalid");
    assertThat(user.getName()).isEqualTo(CustomerIdentity.ERASED_NAME);
    assertThat(user.getPhone()).isEmpty();
    assertThat(user.getEmailVerifiedAt()).isEmpty();
    assertThat(user.getPasswordHash()).isEqualTo("{noop}unusable");
    assertThat(user.getStatus()).isEqualTo(UserStatus.DISABLED);
    assertThat(user.isDeleted()).isTrue();
    assertThat(customer).asString().doesNotContain(email);
  }

  @Test
  void erase_staffAccount_isRefused() {
    User user = saved(Role.MANAGER);
    CustomerIdentity holder = new CustomerIdentity(user.getId(), email);

    assertThatThrownBy(() -> user.erase(holder, "{noop}unusable", Instant.EPOCH))
        .isInstanceOf(IllegalStateException.class);
    assertThat(user.getEmail()).isEqualTo(email);
  }

  private User saved(Role role) {
    User user = new User(email, "{noop}x", "Ana", role);
    ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
    return user;
  }
}
