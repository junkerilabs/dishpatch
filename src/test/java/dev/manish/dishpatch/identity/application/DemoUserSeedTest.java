package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.seed.DemoSeed;
import dev.manish.dishpatch.shared.seed.DemoSeedProperties;
import dev.manish.dishpatch.support.TestData;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.password.CompromisedPasswordChecker;
import org.springframework.security.crypto.password.PasswordEncoder;

class DemoUserSeedTest {

  private final UserRepository users = mock(UserRepository.class);
  private final StaffLocations staffLocations = mock(StaffLocations.class);
  private final PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);

  @Test
  void seed_withRefusedPassword_failsAndSavesNoUser() {
    when(users.findByEmail(any())).thenReturn(Optional.empty());
    String tooShort = TestData.password().substring(0, PasswordPolicy.MIN_LENGTH - 1);

    assertThatThrownBy(() -> seedWith(tooShort).seed(atLocation()))
        .isInstanceOf(DomainException.class);
    verify(users, never()).saveAndFlush(any(User.class));
    verifyNoInteractions(passwordEncoder, staffLocations);
  }

  @Test
  void seed_beforeTheLocationStep_isRefused() {
    DemoUserSeed seed = seedWith(TestData.password());

    assertThatIllegalStateException().isThrownBy(() -> seed.seed(DemoSeed.NOTHING));
    verifyNoInteractions(users, passwordEncoder, staffLocations);
  }

  private DemoUserSeed seedWith(String password) {
    return new DemoUserSeed(
        users,
        staffLocations,
        new PasswordPolicy(mock(CompromisedPasswordChecker.class)),
        passwordEncoder,
        new DemoSeedProperties(password));
  }

  private static DemoSeed atLocation() {
    return DemoSeed.NOTHING.withTenantId(UUID.randomUUID()).withLocationId(UUID.randomUUID());
  }
}
