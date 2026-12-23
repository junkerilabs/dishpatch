package dev.manish.dishpatch.identity.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.identity.domain.EmailChanged;
import dev.manish.dishpatch.identity.domain.PasswordChanged;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.event.EventListener;

/**
 * Schedules the account emails as side-effect tasks inside the business transaction (ADR 0013), so
 * a rolled-back change sends nothing. The task data holds ids only; {@link PasswordEmails} and
 * {@link EmailChangeEmails} load the address and issue the token when the task runs, so neither
 * lands in {@code scheduled_tasks}.
 */
public class AccountEmails {

  /** The task that sends a password reset link. */
  public static final TaskDescriptor<UserEmail> PASSWORD_RESET =
      TaskDescriptor.of("identity-password-reset-email", UserEmail.class);

  /** The task that invites a person to the staff. */
  public static final TaskDescriptor<UserEmail> INVITATION =
      TaskDescriptor.of("identity-invitation-email", UserEmail.class);

  /** The task that confirms a password change or reset. */
  public static final TaskDescriptor<UserEmail> PASSWORD_CHANGED =
      TaskDescriptor.of("identity-password-changed-email", UserEmail.class);

  /** The task that asks a user to confirm a new email address. */
  public static final TaskDescriptor<UserEmail> EMAIL_CHANGE =
      TaskDescriptor.of("identity-email-change-email", UserEmail.class);

  /** The task that tells the old address that the sign-in email changed. */
  public static final TaskDescriptor<UserEmail> EMAIL_CHANGED =
      TaskDescriptor.of("identity-email-changed-email", UserEmail.class);

  /** The task that asks a new customer to confirm their email address (KAN-241). */
  public static final TaskDescriptor<UserEmail> EMAIL_VERIFICATION =
      TaskDescriptor.of("identity-email-verification-email", UserEmail.class);

  /** The task that tells an account's owner that someone tried to sign up with its address. */
  public static final TaskDescriptor<UserEmail> ACCOUNT_EXISTS =
      TaskDescriptor.of("identity-account-exists-email", UserEmail.class);

  private final SchedulerClient scheduler;
  private final Clock clock;

  /**
   * Creates the scheduler of account emails.
   *
   * @param scheduler db-scheduler's client
   * @param clock the time source
   */
  public AccountEmails(SchedulerClient scheduler, Clock clock) {
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Schedules a reset email for a user in the current tenant.
   *
   * @param userId the user
   * @param now the time of the request
   */
  public void scheduleReset(UUID userId, Instant now) {
    schedule(PASSWORD_RESET, userId, now);
  }

  /**
   * Schedules the invitation of a new staff member in the current tenant.
   *
   * @param userId the invited user
   * @param now the time of the invitation
   */
  public void scheduleInvitation(UUID userId, Instant now) {
    schedule(INVITATION, userId, now);
  }

  /**
   * Schedules the email that asks a new customer in the current tenant to confirm their address.
   *
   * @param userId the user
   * @param now the time of the sign-up or of the request for a new link
   */
  public void scheduleVerification(UUID userId, Instant now) {
    schedule(EMAIL_VERIFICATION, userId, now);
  }

  /**
   * Schedules the notice to an account's owner that someone tried to sign up with its address.
   *
   * @param userId the account's user
   * @param now the time of the sign-up attempt
   */
  public void scheduleAccountExists(UUID userId, Instant now) {
    schedule(ACCOUNT_EXISTS, userId, now);
  }

  /**
   * Schedules the confirmation of a password change or reset. Runs in the transaction that saved
   * the new password, so both commit or neither does.
   *
   * @param event the change
   */
  @EventListener
  public void onPasswordChanged(PasswordChanged event) {
    schedule(PASSWORD_CHANGED, event.userId(), clock.instant());
  }

  /**
   * Schedules the confirmation email for a user's newest email change request.
   *
   * @param userId the user
   * @param now the time of the request
   */
  public void scheduleEmailChange(UUID userId, Instant now) {
    schedule(EMAIL_CHANGE, userId, now);
  }

  /**
   * Schedules the notice to the old address. Runs in the transaction that saved the new address, so
   * both commit or neither does.
   *
   * @param event the change
   */
  @EventListener
  public void onEmailChanged(EmailChanged event) {
    schedule(EMAIL_CHANGED, event.userId(), clock.instant());
  }

  /**
   * Schedules one email to run now. The instance id is the user and the time of the request, so
   * scheduling the same request twice adds nothing, while a later request is never blocked by an
   * earlier task that is kept as failed.
   *
   * @param task the email task
   * @param userId the user
   * @param at the time of the request
   */
  private void schedule(TaskDescriptor<UserEmail> task, UUID userId, Instant at) {
    scheduler.scheduleIfNotExists(
        task.instance(userId + "@" + at.toEpochMilli()).data(UserEmail.of(userId)).scheduledTo(at));
  }

  /**
   * The data of an account email task.
   *
   * @param userId the user to write to
   * @param tenantId the user's tenant
   * @param requestId the request that asked for the email, for its log lines
   */
  public record UserEmail(UUID userId, UUID tenantId, String requestId)
      implements TenantTaskData, RequestIdTaskData {

    /**
     * Data for a user of the current tenant, from the current request.
     *
     * @param userId the user
     * @return the data
     */
    static UserEmail of(UUID userId) {
      // skipcq: JAVA-W1035 a record with three fields, not a class of static members
      return new UserEmail(
          userId, TenantTaskData.currentTenantId(), RequestIdTaskData.currentRequestId());
    }
  }
}
