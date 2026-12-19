package dev.manish.dishpatch.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
}
