package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.kagkarlsson.scheduler.task.ExecutionContext;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.schedule.CronSchedule;
import dev.manish.dishpatch.identity.domain.OperatorTotpEnrolment;
import dev.manish.dishpatch.identity.infrastructure.OperatorRecoveryCodeRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorTotpEnrolmentRepository;
import dev.manish.dishpatch.shared.Branding;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.support.ThrowawayKeysets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** Moving operators' authenticator secrets to the primary key after a key rotation. */
class OperatorTotpKeyRotationTest {

  private static final Instant NOW = Instant.now();
  private static final Instant PENDING_UNTIL = NOW.plus(Duration.ofMinutes(10));

  private static final String SECRET = "JBSWY3DPEHPK3PXP";

  private final OperatorTotpEnrolmentRepository enrolments = mock();
  private final String oldKeyset = ThrowawayKeysets.generate();
  private final String rotatedKeyset = ThrowawayKeysets.rotate(oldKeyset);
  private final SecretCipher oldCipher = ThrowawayKeysets.cipher(oldKeyset);
  private final SecretCipher rotatedCipher = ThrowawayKeysets.cipher(rotatedKeyset);

  @Test
  void moveAllToPrimaryKey_reencryptsOnlyTheOldKeysSecrets_soTheyStillDecrypt() {
    UUID onOldKey = UUID.randomUUID();
    UUID onNewKey = UUID.randomUUID();
    String oldCiphertext = oldCipher.encrypt(SECRET, context(onOldKey));
    String newCiphertext = rotatedCipher.encrypt(SECRET, context(onNewKey));
    when(enrolments.findAll())
        .thenReturn(
            List.of(
                new OperatorTotpEnrolment(onOldKey, oldCiphertext, PENDING_UNTIL, NOW),
                new OperatorTotpEnrolment(onNewKey, newCiphertext, PENDING_UNTIL, NOW)));
    when(enrolments.reencrypt(any(), anyString(), anyString())).thenReturn(1);

    assertThat(authenticators(rotatedCipher).moveAllToPrimaryKey()).isEqualTo(1);

    ArgumentCaptor<String> moved = ArgumentCaptor.forClass(String.class);
    verify(enrolments).reencrypt(any(), eq(oldCiphertext), moved.capture());
    verify(enrolments, never()).reencrypt(any(), eq(newCiphertext), anyString());
    assertThat(rotatedCipher.isOnPrimaryKey(moved.getValue())).isTrue();
    assertThat(rotatedCipher.decrypt(moved.getValue(), context(onOldKey))).isEqualTo(SECRET);
  }

  @Test
  void moveAllToPrimaryKey_rowChangedMeanwhile_isNotCounted() {
    UUID operator = UUID.randomUUID();
    when(enrolments.findAll())
        .thenReturn(
            List.of(
                new OperatorTotpEnrolment(
                    operator, oldCipher.encrypt(SECRET, context(operator)), PENDING_UNTIL, NOW)));
    // The conditional update matched no row: the operator re-enrolled since it was read.
    when(enrolments.reencrypt(any(), anyString(), anyString())).thenReturn(0);

    assertThat(authenticators(rotatedCipher).moveAllToPrimaryKey()).isZero();
  }

  @Test
  void moveAllToPrimaryKey_noRotation_changesNothing() {
    UUID operator = UUID.randomUUID();
    when(enrolments.findAll())
        .thenReturn(
            List.of(
                new OperatorTotpEnrolment(
                    operator, oldCipher.encrypt(SECRET, context(operator)), PENDING_UNTIL, NOW)));

    assertThat(authenticators(oldCipher).moveAllToPrimaryKey()).isZero();
    verify(enrolments, never()).reencrypt(any(), anyString(), anyString());
  }

  @Test
  void task_runsAt0340Utc_andMovesTheSecrets() {
    OperatorAuthenticators authenticators = mock();
    RecurringTask<Void> task =
        new OperatorTotpKeyRotation().operatorTotpKeyRotationTask(authenticators);

    assertThat(task.getName()).isEqualTo(OperatorTotpKeyRotation.TASK_NAME);
    assertThat(task.getSchedule())
        .isInstanceOfSatisfying(
            CronSchedule.class,
            cron -> {
              assertThat(cron.getPattern()).isEqualTo("0 40 3 * * *");
              assertThat(cron.getZoneId()).isEqualTo(ZoneOffset.UTC);
            });

    task.executeRecurringly(
        new TaskInstance<>(OperatorTotpKeyRotation.TASK_NAME, RecurringTask.INSTANCE),
        mock(ExecutionContext.class));

    verify(authenticators).moveAllToPrimaryKey();
  }

  private OperatorAuthenticators authenticators(SecretCipher cipher) {
    return new OperatorAuthenticators(
        enrolments,
        mock(OperatorRecoveryCodeRepository.class),
        cipher,
        new BCryptPasswordEncoder(4),
        Clock.systemUTC(),
        new Branding("Coneeko"));
  }

  // Matches OperatorAuthenticators: each secret is bound to its column and operator.
  private static String context(UUID operatorId) {
    return "operator_totp_enrolments.secret_ciphertext:%s".formatted(operatorId);
  }
}
