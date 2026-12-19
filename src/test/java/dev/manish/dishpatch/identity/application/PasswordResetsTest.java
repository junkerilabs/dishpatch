package dev.manish.dishpatch.identity.application;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.SignInLockouts;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

class PasswordResetsTest {

  private final UserRepository users = mock();
  private final PasswordResetTokenRepository tokens = mock();
  private final AccountEmails emails = mock();
  private final PasswordResets resets =
      new PasswordResets(
          users,
          tokens,
          emails,
          mock(PasswordPolicy.class),
          mock(PasswordEncoder.class),
          mock(SignInLockouts.class),
          new PasswordResetProperties(
              URI.create("https://shop.pasta.test/reset"), Duration.ofMinutes(30), 3),
          Clock.fixed(Instant.parse("2027-01-01T12:00:00Z"), ZoneOffset.UTC));

  @Test
  void requestReset_disabledAccount_sendsNothing() {
    User disabled = new User("ada@pasta.test", "hash", "Ada", Role.CUSTOMER);
    disabled.disable();
    when(users.findByEmail("ada@pasta.test")).thenReturn(Optional.of(disabled));

    resets.requestReset(" Ada@Pasta.Test ");

    verifyNoInteractions(tokens, emails);
  }
}
