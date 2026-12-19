package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.authentication.TestingAuthenticationToken;

class LocationAccessTest {

  private final LocationAccess access = new LocationAccess();

  @ParameterizedTest
  @CsvSource({"ROLE_OWNER,true", "ROLE_MANAGER,true", "ROLE_STAFF,false", "ROLE_CUSTOMER,false"})
  void canManage_byRole(String authority, boolean expected) {
    assertThat(
            access.canManage(
                UUID.randomUUID(), new TestingAuthenticationToken("user", "", authority)))
        .isEqualTo(expected);
  }

  @Test
  void canManage_withoutLocationOrCaller_isFalse() {
    assertThat(access.canManage(null, new TestingAuthenticationToken("u", "", "ROLE_OWNER")))
        .isFalse();
    assertThat(access.canManage(UUID.randomUUID(), null)).isFalse();
  }
}
