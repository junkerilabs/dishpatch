package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.EmailChangeRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.TestData;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;

class EmailChangesTest {

  private final UserRepository users = mock();
  private final EmailChangeRepository changes = mock();
  private final AccountEmails emails = mock();
  private final EmailChanges emailChanges =
      new EmailChanges(
          users,
          changes,
          emails,
          mock(PasswordEncoder.class),
          new EmailChangeProperties(
              URI.create("https://shop.pasta.test/confirm-email"), Duration.ofHours(24)),
          mock(ApplicationEventPublisher.class),
          Clock.systemUTC());

  @Test
  void request_accountGoneOrDisabled_asksToSignInAgain() {
    UUID userId = UUID.randomUUID();
    when(users.findByIdAndStatus(userId, UserStatus.ACTIVE)).thenReturn(Optional.empty());

    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> emailChanges.request(userId, TestData.email(), TestData.password()))
        .satisfies(
            refusal -> assertThat(refusal.code()).isEqualTo(IdentityErrorCode.INVALID_CREDENTIALS));
    verifyNoInteractions(changes, emails);
  }
}
