package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.domain.PasswordResetToken;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.SignInLockouts;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.support.TestData;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

class PasswordResetsTest {

  private final UserRepository users = mock();
  private final PasswordResetTokenRepository tokens = mock();
  private final AccountEmails emails = mock();
  private final PasswordEncoder encoder = mock();
  private final PasswordResets resets =
      new PasswordResets(
          users,
          tokens,
          emails,
          mock(PasswordPolicy.class),
          encoder,
          mock(SignInLockouts.class),
          new PasswordResetProperties(
              URI.create("https://shop.pasta.test/reset"), Duration.ofMinutes(30), 3),
          Clock.fixed(Instant.parse("2027-01-01T12:00:00Z"), ZoneOffset.UTC));

  @Test
  void requestReset_disabledAccount_sendsNothing() {
    String email = TestData.email();
    User disabled = new User(email, "hash", "Ada", Role.CUSTOMER);
    disabled.disable();
    when(users.findByEmail(email)).thenReturn(Optional.of(disabled));

    resets.requestReset(" " + email.toUpperCase(Locale.ROOT) + " ");

    verifyNoInteractions(tokens, emails);
  }

  @Test
  void reset_verifiedAddress_keepsItsVerificationTime() {
    Instant verifiedAt = Instant.parse("2026-06-01T00:00:00Z");
    User user = new User("ana@example.com", "{noop}old", "Ana", Role.CUSTOMER);
    user.markEmailVerified(verifiedAt);
    PasswordResetToken token =
        new PasswordResetToken(
            UUID.randomUUID(), OpaqueTokens.hash("t"), Instant.parse("2027-01-02T00:00:00Z"));
    given(tokens.findLockedByTokenHash(OpaqueTokens.hash("t"))).willReturn(Optional.of(token));
    given(users.findByIdAndStatus(token.getUserId(), UserStatus.ACTIVE))
        .willReturn(Optional.of(user));
    given(encoder.encode("a new passphrase")).willReturn("{noop}new");

    resets.reset("t", "a new passphrase");

    assertThat(user.getEmailVerifiedAt()).contains(verifiedAt);
  }
}
