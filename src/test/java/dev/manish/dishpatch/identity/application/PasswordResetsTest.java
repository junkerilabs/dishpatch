package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.domain.PasswordResetToken;
import dev.manish.dishpatch.identity.domain.PasswordResetTokenPurpose;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetEmailRequestRepository;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.SignInLockouts;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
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
import org.mockito.InOrder;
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
          mock(PasswordResetEmailRequestRepository.class),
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
    String code = TestData.hex(32);
    Instant verifiedAt = Instant.parse("2026-06-01T00:00:00Z");
    User user = new User(TestData.email(), "{noop}old", TestData.fullName(), Role.CUSTOMER);
    user.markEmailVerified(verifiedAt);
    PasswordResetToken token =
        new PasswordResetToken(
            UUID.randomUUID(), OpaqueTokens.hash(code), Instant.parse("2027-01-02T00:00:00Z"));
    given(tokens.findUserIdByTokenHash(OpaqueTokens.hash(code)))
        .willReturn(Optional.of(token.getUserId()));
    given(users.lockById(token.getUserId())).willReturn(Optional.of(token.getUserId()));
    given(tokens.findLockedByTokenHash(OpaqueTokens.hash(code))).willReturn(Optional.of(token));
    given(users.findByIdAndStatus(token.getUserId(), UserStatus.ACTIVE))
        .willReturn(Optional.of(user));
    String newPassword = TestData.password();
    given(encoder.encode(newPassword)).willReturn("{noop}new");

    resets.reset(code, newPassword);

    assertThat(user.getEmailVerifiedAt()).contains(verifiedAt);
    InOrder locks = inOrder(users, tokens);
    locks.verify(users).lockById(token.getUserId());
    locks.verify(tokens).findLockedByTokenHash(OpaqueTokens.hash(code));
    // A completed reset spends outstanding links of every kind, not only its own.
    Instant now = Instant.parse("2027-01-01T12:00:00Z");
    verify(tokens).spendUnusedForUser(user.getId(), PasswordResetTokenPurpose.RESET, now);
    verify(tokens).spendUnusedForUser(user.getId(), PasswordResetTokenPurpose.INVITATION, now);
    verify(tokens).spendUnusedForUser(user.getId(), PasswordResetTokenPurpose.VERIFICATION, now);
  }
}
