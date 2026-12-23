package dev.manish.dishpatch.identity.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.identity.AccountMail;
import dev.manish.dishpatch.identity.application.AccountEmails.UserEmail;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetEmailRequestRepository;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.SignInLockouts;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import dev.manish.dishpatch.shared.web.StorefrontLinks;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Wires password reset, email verification (KAN-241) and the account emails. The email tasks depend
 * only on {@link PasswordEmails} and {@link AccountMail}, never on {@link SchedulerClient}, because
 * db-scheduler builds its scheduler from the task beans.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({PasswordResetProperties.class, EmailVerificationProperties.class})
public class PasswordResetConfiguration {

  private static final Clock CLOCK = Clock.systemUTC();

  /**
   * Schedules account emails.
   *
   * @param scheduler db-scheduler's client
   * @return the scheduler of account emails
   */
  @Bean
  AccountEmails accountEmails(SchedulerClient scheduler) {
    return new AccountEmails(scheduler, CLOCK);
  }

  /**
   * Builds account emails when their tasks run.
   *
   * @param users the user table
   * @param tokens the reset token table
   * @param properties the reset page and link lifetime
   * @param links points each link at the restaurant's own domain
   * @return the builder
   */
  @Bean
  PasswordEmails passwordEmails(
      UserRepository users,
      PasswordResetTokenRepository tokens,
      PasswordResetProperties properties,
      StorefrontLinks links) {
    return new PasswordEmails(users, tokens, properties, links, CLOCK);
  }

  /**
   * Forgot and reset password.
   *
   * @param users the user table
   * @param tokens the reset token table
   * @param requests accepted reset email requests
   * @param emails schedules the reset email
   * @param passwordPolicy the rules a new password must meet
   * @param passwordEncoder hashes the new password
   * @param lockouts clears a sign-in lock after a reset
   * @param properties the cap on reset emails
   * @return the use cases
   */
  @Bean
  PasswordResets passwordResets(
      UserRepository users,
      PasswordResetTokenRepository tokens,
      PasswordResetEmailRequestRepository requests,
      AccountEmails emails,
      PasswordPolicy passwordPolicy,
      PasswordEncoder passwordEncoder,
      SignInLockouts lockouts,
      PasswordResetProperties properties) {
    return new PasswordResets(
        users,
        tokens,
        requests,
        emails,
        passwordPolicy,
        passwordEncoder,
        lockouts,
        properties,
        CLOCK);
  }

  /**
   * Sends a reset link: issues a fresh token and emails it, retried with backoff.
   *
   * @param emails issues the token and builds the email
   * @param mail sends it
   * @return the task
   */
  @Bean
  OneTimeTask<UserEmail> passwordResetEmailTask(PasswordEmails emails, AccountMail mail) {
    return Tasks.oneTime(AccountEmails.PASSWORD_RESET)
        .onFailure(SideEffectRetries.<UserEmail>retryThenKeep())
        .execute((instance, context) ->
            emails.issueReset(instance.getData().userId()).ifPresent(mail::sendPasswordReset));
  }

  /**
   * Confirms a password change or reset by email, retried with backoff.
   *
   * @param emails builds the email
   * @param mail sends it
   * @return the task
   */
  @Bean
  OneTimeTask<UserEmail> passwordChangedEmailTask(PasswordEmails emails, AccountMail mail) {
    return Tasks.oneTime(AccountEmails.PASSWORD_CHANGED)
        .onFailure(SideEffectRetries.<UserEmail>retryThenKeep())
        .execute((instance, context) ->
            emails
                .passwordChanged(instance.getData().userId())
                .ifPresent(mail::sendPasswordChanged));
  }

  /**
   * Email verification for customer accounts.
   *
   * @param users the user table
   * @param tokens the reset token table, which also holds verification tokens
   * @param emails schedules the emails
   * @param properties the hourly cap on emails with a link
   * @param events publishes audit events
   * @return the use cases
   */
  @Bean
  EmailVerifications emailVerifications(
      UserRepository users,
      PasswordResetTokenRepository tokens,
      AccountEmails emails,
      PasswordResetProperties properties,
      ApplicationEventPublisher events) {
    return new EmailVerifications(users, tokens, emails, properties, events, CLOCK);
  }

  /**
   * Sends a verification link: issues a fresh token and emails it, retried with backoff.
   *
   * @param emails issues the token and builds the email
   * @param mail sends it
   * @param verification the verification page and link lifetime
   * @return the task
   */
  @Bean
  OneTimeTask<UserEmail> emailVerificationEmailTask(
      PasswordEmails emails, AccountMail mail, EmailVerificationProperties verification) {
    return Tasks.oneTime(AccountEmails.EMAIL_VERIFICATION)
        .onFailure(SideEffectRetries.<UserEmail>retryThenKeep())
        .execute((instance, context) ->
            emails
                .issueVerification(instance.getData().userId(), verification)
                .ifPresent(mail::sendEmailVerification));
  }

  /**
   * Tells an account's owner that someone tried to sign up with its address, with a reset link,
   * retried with backoff.
   *
   * @param emails issues the token and builds the email
   * @param mail sends it
   * @return the task
   */
  @Bean
  OneTimeTask<UserEmail> accountExistsEmailTask(PasswordEmails emails, AccountMail mail) {
    return Tasks.oneTime(AccountEmails.ACCOUNT_EXISTS)
        .onFailure(SideEffectRetries.<UserEmail>retryThenKeep())
        .execute((instance, context) ->
            emails
                .issueAccountExists(instance.getData().userId())
                .ifPresent(mail::sendAccountExists));
  }
}
