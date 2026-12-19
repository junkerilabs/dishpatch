package dev.manish.dishpatch.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class UserTest {

  @Test
  void newUser_isActiveWithNoFailedSignIns() {
    User user = new User(" Ada@Pasta.Test ", "hash", "Ada", Role.CUSTOMER);

    assertThat(user.getEmail()).isEqualTo("ada@pasta.test");
    assertThat(user.getFailedLoginCount()).isZero();
    assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
  }
}
