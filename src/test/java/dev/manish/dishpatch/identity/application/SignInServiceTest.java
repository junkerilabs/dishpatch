package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.TestData;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionOperations;

class SignInServiceTest {

  private final SignInAccounts accounts = mock();
  private final RefreshTokens refreshTokens = mock();
  private final UserRepository users = mock();
  private final PasswordEncoder passwordEncoder = mock();
  private final EmailVerifications verifications = mock();
  private final SignInService service =
      new SignInService(
          users,
          accounts,
          mock(PasswordPolicy.class),
          passwordEncoder,
          mock(AuthenticationManager.class),
          mock(AccessTokenIssuer.class),
          refreshTokens,
          verifications,
          mock(StaffAuthenticators.class),
          mock(Passkeys.class),
          TransactionOperations.withoutTransaction());

  @Test
  void register_newEmail_savesCustomerAndSendsTheVerificationLink() {
    String email = TestData.email();
    when(passwordEncoder.encode(any())).thenReturn("{noop}x");
    when(users.findByEmail(email)).thenReturn(Optional.empty());
    when(users.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));

    service.register(email, TestData.password(), TestData.fullName());

    ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
    verify(users).saveAndFlush(saved.capture());
    assertThat(saved.getValue().getRoles()).containsExactly(Role.CUSTOMER);
    assertThat(saved.getValue().getEmailVerifiedAt()).isEmpty();
    verify(verifications).signedUp(saved.getValue());
  }

  @Test
  void register_takenEmail_savesNothingAndTellsTheOwner() {
    String email = TestData.email();
    User owner = new User(email, "{noop}x", TestData.fullName(), Role.CUSTOMER);
    when(passwordEncoder.encode(any())).thenReturn("{noop}x");
    when(users.findByEmail(email)).thenReturn(Optional.of(owner));

    service.register(email, TestData.password(), TestData.fullName());

    verify(users, never()).saveAndFlush(any());
    verify(verifications).signUpAttempted(owner);
    verify(verifications, never()).signedUp(any());
  }

  @Test
  void refresh_accountGoneOrDisabled_endsTheSessionAndAsksToSignInAgain() {
    UUID userId = UUID.randomUUID();
    UUID familyId = UUID.randomUUID();
    String cookie = TestData.secret("", 43);
    RefreshTokens.IssuedRefreshToken next =
        new RefreshTokens.IssuedRefreshToken(
            TestData.secret("", 43), Instant.parse("2027-01-18T00:00:00Z"));
    when(refreshTokens.rotate(cookie, SessionKind.BROWSER))
        .thenReturn(Optional.of(new RefreshTokens.Rotation(userId, familyId, next)));
    when(accounts.loadById(userId)).thenReturn(Optional.empty());

    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> service.refresh(cookie, SessionKind.BROWSER))
        .satisfies(refusal ->
            assertThat(refusal.code()).isEqualTo(IdentityErrorCode.INVALID_REFRESH_TOKEN));
    verify(refreshTokens).endSession(familyId);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "  "})
  void refresh_noCookie_asksToSignInAgainWithoutTouchingSessions(String cookie) {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> service.refresh(cookie, SessionKind.BROWSER))
        .satisfies(refusal ->
            assertThat(refusal.code()).isEqualTo(IdentityErrorCode.INVALID_REFRESH_TOKEN));
    verifyNoInteractions(refreshTokens);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "  "})
  void signOut_noCookie_changesNothing(String cookie) {
    service.signOut(cookie, SessionKind.BROWSER);

    verifyNoInteractions(refreshTokens);
  }

  @Test
  void signOut_cookie_endsItsSession() {
    String cookie = TestData.secret("", 43);

    service.signOut(cookie, SessionKind.BROWSER);

    verify(refreshTokens).endSession(cookie, SessionKind.BROWSER);
  }
}
