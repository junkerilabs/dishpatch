package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.support.TestData;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SignInUserTest {

  private static final UUID TENANT = UUID.randomUUID();
  private static final String EMAIL = TestData.email();

  @Test
  void equals_sameIdAndEmail_isEqualWithTheSameHashCode() {
    UUID id = UUID.randomUUID();
    SignInUser first = user(id, Set.of(Role.CUSTOMER));
    SignInUser second = user(id, Set.of(Role.CUSTOMER));

    assertThat(first).isEqualTo(second).hasSameHashCodeAs(second);
  }

  @Test
  void equals_otherIdWithTheSameEmail_isNotEqual() {
    assertThat(user(UUID.randomUUID(), Set.of(Role.CUSTOMER)))
        .isNotEqualTo(user(UUID.randomUUID(), Set.of(Role.CUSTOMER)));
  }

  @Test
  void equals_sameIdWithAnotherEmail_isNotEqual() {
    UUID id = UUID.randomUUID();
    SignInUser other =
        new SignInUser(
            id, TENANT, TestData.email(), "hash", true, false, true, Set.of(Role.CUSTOMER));

    assertThat(user(id, Set.of(Role.CUSTOMER))).isNotEqualTo(other);
  }

  @Test
  void equals_somethingElse_isNotEqual() {
    assertThat(user(UUID.randomUUID(), Set.of(Role.CUSTOMER))).isNotEqualTo(EMAIL);
  }

  private static SignInUser user(UUID id, Set<Role> roles) {
    return new SignInUser(id, TENANT, EMAIL, "hash", true, false, true, roles);
  }
}
