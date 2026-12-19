package dev.manish.dishpatch.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class UserTest {

  @Test
  void newUser_isActiveWithNoFailedSignIns() {
    User user = new User(" Ada@Pasta.Test ", "hash", "Ada", Role.CUSTOMER);

    assertThat(user.getEmail()).isEqualTo("ada@pasta.test");
    assertThat(user.getFailedLoginCount()).isZero();
    assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
  }

  @Test
  void rename_changesTheName() {
    User user = new User("ana@example.com", "{noop}x", "Ana", Role.CUSTOMER);

    user.rename("Ana Lima");

    assertThat(user.getName()).isEqualTo("Ana Lima");
  }

  @Test
  void rename_refusesBlankName() {
    User user = new User("ana@example.com", "{noop}x", "Ana", Role.CUSTOMER);

    assertThatThrownBy(() -> user.rename(" \t")).isInstanceOf(IllegalArgumentException.class);
    assertThat(user.getName()).isEqualTo("Ana");
  }

  @Test
  void revoke_removesOnlyThatRoleAndIgnoresRolesNotHeld() {
    User user = new User("ana@example.com", "{noop}x", "Ana", Role.CUSTOMER);
    user.grant(Role.STAFF);

    user.revoke(Role.CUSTOMER);
    user.revoke(Role.CUSTOMER);

    assertThat(user.getRoles()).containsExactly(Role.STAFF);
  }

  @Test
  void changesBeforeTheFirstSave_recordNoEvents() {
    User user = new User("ana@example.com", "{noop}x", "Ana", Role.CUSTOMER);
    Instant verifiedAt = Instant.parse("2027-01-01T12:00:00Z");

    user.grant(Role.STAFF);
    user.changePassword("{noop}y");
    user.changeEmail(" Ana.Lima@Example.com ", verifiedAt);

    assertThat(user.getPasswordHash()).isEqualTo("{noop}y");
    assertThat(user.getEmail()).isEqualTo("ana.lima@example.com");
    assertThat(user.getEmailVerifiedAt()).contains(verifiedAt);
    assertThat(user.domainEvents()).isEmpty();
  }

  @Test
  void disable_alreadyDisabled_changesNothing() {
    User user = new User("ana@example.com", "{noop}x", "Ana", Role.CUSTOMER);

    user.disable();
    user.disable();

    assertThat(user.getStatus()).isEqualTo(UserStatus.DISABLED);
    assertThat(user.domainEvents()).isEmpty();
  }
}
