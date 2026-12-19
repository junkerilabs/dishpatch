package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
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
    RefreshTokens.IssuedRefreshToken next =
        new RefreshTokens.IssuedRefreshToken("next", Instant.parse("2027-01-18T00:00:00Z"));
    when(refreshTokens.rotate("token"))
        .thenReturn(Optional.of(new RefreshTokens.Rotation(userId, familyId, next)));
    when(accounts.loadById(userId)).thenReturn(Optional.empty());

    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> service.refresh("token"))
        .satisfies(refusal ->
            assertThat(refusal.code()).isEqualTo(IdentityErrorCode.INVALID_REFRESH_TOKEN));
    verify(refreshTokens).endSession(familyId);
  }
}
