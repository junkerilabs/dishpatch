package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.kagkarlsson.scheduler.task.ExecutionContext;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import dev.manish.dishpatch.identity.domain.UserAuthenticator;
import dev.manish.dishpatch.identity.infrastructure.StaffSignInSettingsRepository;
import dev.manish.dishpatch.identity.infrastructure.UserAuthenticatorRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRecoveryCodeRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.jobs.TenantJobs;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.ThrowawayKeysets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;

/** After a key rotation, staff's authenticator secrets move to the new key and still work. */
class StaffAuthenticatorKeyRotationTest {

  private static final Instant NOW = Instant.now();

  private final TenantJobs tenants = mock();
  private final StaffAuthenticators authenticators = mock();
  private final StaffPins pins = mock();
  private final RecurringTask<Void> task =
      new StaffAuthenticatorConfiguration()
          .staffAuthenticatorKeyRotationTask(tenants, authenticators, pins);

  @Test
  void moveToPrimaryKey_movesOnlySecretsOnAnOldKey_andTheirCodesStillWork() {
    String oldKeyset = ThrowawayKeysets.generate();
    SecretCipher rotated = ThrowawayKeysets.cipher(ThrowawayKeysets.rotate(oldKeyset));
    AuthenticatorSecrets before = secrets(ThrowawayKeysets.cipher(oldKeyset));
    AuthenticatorSecrets after = secrets(rotated);
    UserAuthenticator onOldKey = authenticator(before);
    UserAuthenticator onNewKey = authenticator(after);
    String untouched = onNewKey.getSecretCiphertext();
    UserAuthenticatorRepository repository = mock();
    when(repository.findAllLocked()).thenReturn(List.of(onOldKey, onNewKey));
    StaffAuthenticators staff =
        new StaffAuthenticators(
            mock(UserRepository.class),
            repository,
            mock(UserRecoveryCodeRepository.class),
            mock(StaffSignInSettingsRepository.class),
            mock(RefreshTokens.class),
            after,
            mock(PasswordEncoder.class),
            mock(ApplicationEventPublisher.class),
            Clock.systemUTC());

    assertThat(staff.moveToPrimaryKey()).isEqualTo(1);

    assertThat(rotated.isOnPrimaryKey(onOldKey.getSecretCiphertext())).isTrue();
    assertThat(onNewKey.getSecretCiphertext()).isEqualTo(untouched);
  }

  @Test
  void task_visitsEveryTenant() {
    when(tenants.forEachActiveTenant(eq(StaffAuthenticatorConfiguration.ROTATION_TASK_NAME), any()))
        .thenAnswer(call -> {
          Consumer<UUID> work = call.getArgument(1);
          work.accept(UUID.randomUUID());
          return new TenantJobs.Summary(1, 0);
        });

    run();

    verify(authenticators).moveToPrimaryKey();
  }

  @Test
  void task_anyTenantFailing_failsTheRun() {
    when(tenants.forEachActiveTenant(any(), any())).thenReturn(new TenantJobs.Summary(4, 1));

    assertThatIllegalStateException()
        .isThrownBy(this::run)
        .withMessageContaining("1 tenants")
        .withMessageContaining("keep the old key");
  }

  private void run() {
    task.executeRecurringly(
        new TaskInstance<>(
            StaffAuthenticatorConfiguration.ROTATION_TASK_NAME, RecurringTask.INSTANCE),
        mock(ExecutionContext.class));
  }

  private static UserAuthenticator authenticator(AuthenticatorSecrets secrets) {
    UUID userId = UUID.randomUUID();
    return new UserAuthenticator(
        userId, secrets.create(userId, TestData.email()).ciphertext(), NOW);
  }

  private static AuthenticatorSecrets secrets(SecretCipher cipher) {
    return new AuthenticatorSecrets(
        cipher, Clock.systemUTC(), "Coneeko", "user_authenticators.secret_ciphertext");
  }
}
