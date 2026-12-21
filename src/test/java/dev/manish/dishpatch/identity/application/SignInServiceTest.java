package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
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
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.crypto.password.PasswordEncoder;

class SignInServiceTest {

  private final SignInAccounts accounts = mock();
  private final RefreshTokens refreshTokens = mock();
  private final SignInService service =
      new SignInService(
          mock(UserRepository.class),
          accounts,
          mock(PasswordPolicy.class),
          mock(PasswordEncoder.class),
          mock(AuthenticationManager.class),
          mock(AccessTokenIssuer.class),
          refreshTokens);

  @Test
  void refresh_accountGoneOrDisabled_endsTheSessionAndAsksToSignInAgain() {
    UUID userId = UUID.randomUUID();
    UUID familyId = UUID.randomUUID();
    String cookie = TestData.secret("", 43);
    RefreshTokens.IssuedRefreshToken next =
        new RefreshTokens.IssuedRefreshToken(
            TestData.secret("", 43), Instant.parse("2027-01-18T00:00:00Z"));
    when(refreshTokens.rotate(cookie))
        .thenReturn(Optional.of(new RefreshTokens.Rotation(userId, familyId, next)));
    when(accounts.loadById(userId)).thenReturn(Optional.empty());

    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> service.refresh(cookie))
        .satisfies(refusal ->
            assertThat(refusal.code()).isEqualTo(IdentityErrorCode.INVALID_REFRESH_TOKEN));
    verify(refreshTokens).endSession(familyId);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "  "})
  void refresh_noCookie_asksToSignInAgainWithoutTouchingSessions(String cookie) {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> service.refresh(cookie))
        .satisfies(refusal ->
            assertThat(refusal.code()).isEqualTo(IdentityErrorCode.INVALID_REFRESH_TOKEN));
    verifyNoInteractions(refreshTokens);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "  "})
  void signOut_noCookie_changesNothing(String cookie) {
    service.signOut(cookie);

    verifyNoInteractions(refreshTokens);
  }

  @Test
  void signOut_cookie_endsItsSession() {
    String cookie = TestData.secret("", 43);

    service.signOut(cookie);

    verify(refreshTokens).endSession(cookie);
  }
}
