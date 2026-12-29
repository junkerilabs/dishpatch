package dev.manish.dishpatch.identity.application;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.identity.infrastructure.StaffSignInSettingsRepository;
import dev.manish.dishpatch.identity.infrastructure.UserAuthenticatorRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRecoveryCodeRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.Branding;
import dev.manish.dishpatch.shared.jobs.TenantJobs;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Wires the second sign-in step for restaurant staff (KAN-182) and its nightly key rotation. */
@Configuration(proxyBeanMethods = false)
public class StaffAuthenticatorConfiguration {

  /** The rotation task's name in {@code scheduled_tasks}. */
  public static final String ROTATION_TASK_NAME = "identity-staff-totp-rotation";

  private static final Logger LOG = LoggerFactory.getLogger(StaffAuthenticatorConfiguration.class);
  private static final Clock CLOCK = Clock.systemUTC();

  /**
   * The second step's use cases.
   *
   * @param users the user table
   * @param authenticators the authenticator table
   * @param recoveryCodes the recovery code table
   * @param settings each restaurant's rules
   * @param refreshTokens ends sessions after a reset
   * @param cipher encrypts the secrets
   * @param branding the name an authenticator app shows above the code
   * @param passwordEncoder checks passwords and hashes recovery codes
   * @param events publishes audit events
   * @return the use cases
   */
  @Bean
  @SuppressWarnings("ParameterNumber") // skipcq: JAVA-R1000 the use cases' collaborators
  StaffAuthenticators staffAuthenticators(
      UserRepository users,
      UserAuthenticatorRepository authenticators,
      UserRecoveryCodeRepository recoveryCodes,
      StaffSignInSettingsRepository settings,
      RefreshTokens refreshTokens,
      SecretCipher cipher,
      Branding branding,
      PasswordEncoder passwordEncoder,
      ApplicationEventPublisher events) {
    return new StaffAuthenticators(
        users,
        authenticators,
        recoveryCodes,
        settings,
        refreshTokens,
        new AuthenticatorSecrets(
            cipher, CLOCK, branding.name(), "user_authenticators.secret_ciphertext"),
        passwordEncoder,
        events,
        CLOCK);
  }

  /**
   * Moves staff's stored authenticator secrets to the primary encryption key every night at 03:45
   * UTC, after the operators' ones, so that after a key rotation the old key can be removed
   * (docs/operations/secret-encryption.md). The key that hashes the staff's PINs moves with them
   * (KAN-363). A night with no rotation changes no rows.
   *
   * @param tenants runs the work once per active tenant
   * @param authenticators moves one tenant's secrets
   * @param pins moves one tenant's PIN key
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> staffAuthenticatorKeyRotationTask(
      TenantJobs tenants, StaffAuthenticators authenticators, StaffPins pins) {
    return Tasks.recurring(ROTATION_TASK_NAME, Schedules.cron("0 45 3 * * *", ZoneOffset.UTC))
        .execute((instance, context) -> {
          AtomicInteger moved = new AtomicInteger();
          TenantJobs.Summary summary =
              tenants.forEachActiveTenant(
                  ROTATION_TASK_NAME,
                  tenantId ->
                      moved.addAndGet(authenticators.moveToPrimaryKey() + pins.moveToPrimaryKey()));
          LOG.info(
              "Moved {} staff authenticator secrets to the primary encryption key", moved.get());
          if (summary.failed() > 0) {
            // A failed run shows in scheduled_tasks, so nobody removes the old key too early.
            throw new IllegalStateException(
                "%d tenants' authenticator secrets could not be moved; keep the old key"
                    .formatted(summary.failed()));
          }
        });
  }
}
