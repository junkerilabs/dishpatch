package dev.manish.dishpatch.identity.application;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.identity.AccountMail;
import dev.manish.dishpatch.identity.application.AccountEmails.UserEmail;
import dev.manish.dishpatch.identity.infrastructure.EmailChangeRepository;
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
 * Wires the email change (KAN-63) and its two emails. The email tasks depend only on {@link
 * EmailChangeEmails} and {@link AccountMail}, like the password emails, because db-scheduler builds
 * its scheduler from the task beans.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(EmailChangeProperties.class)
public class EmailChangeConfiguration {

  private static final Clock CLOCK = Clock.systemUTC();

  /**
   * Asking for and confirming an email change.
   *
   * @param users the user table
   * @param changes the email change table
   * @param emails schedules the confirmation email
   * @param passwordEncoder checks the current password
   * @param properties how long a link works
   * @param events tells other modules about a new address
   * @return the use cases
   */
  @Bean
  EmailChanges emailChanges(
      UserRepository users,
      EmailChangeRepository changes,
      AccountEmails emails,
      PasswordEncoder passwordEncoder,
      EmailChangeProperties properties,
      ApplicationEventPublisher events) {
    return new EmailChanges(users, changes, emails, passwordEncoder, properties, events, CLOCK);
  }

  /**
   * Builds the email change emails when their tasks run.
   *
   * @param users the user table
   * @param changes the email change table
   * @param properties the confirmation page
   * @param links points each link at the restaurant's own domain
   * @return the builder
   */
  @Bean
  EmailChangeEmails emailChangeEmails(
      UserRepository users,
      EmailChangeRepository changes,
      EmailChangeProperties properties,
      StorefrontLinks links) {
    return new EmailChangeEmails(users, changes, properties, links, CLOCK);
  }

  /**
   * Sends the confirmation link to the new address, retried with backoff.
   *
   * @param emails issues the token and builds the email
   * @param mail sends it
   * @return the task
   */
  @Bean
  OneTimeTask<UserEmail> emailChangeEmailTask(EmailChangeEmails emails, AccountMail mail) {
    return Tasks.oneTime(AccountEmails.EMAIL_CHANGE)
        .onFailure(SideEffectRetries.<UserEmail>retryThenKeep())
        .execute((instance, context) ->
            emails.issueConfirmation(instance.getData().userId()).ifPresent(mail::sendEmailChange));
  }

  /**
   * Tells the old address that the email changed, retried with backoff.
   *
   * @param emails builds the email
   * @param mail sends it
   * @return the task
   */
  @Bean
  OneTimeTask<UserEmail> emailChangedEmailTask(EmailChangeEmails emails, AccountMail mail) {
    return Tasks.oneTime(AccountEmails.EMAIL_CHANGED)
        .onFailure(SideEffectRetries.<UserEmail>retryThenKeep())
        .execute((instance, context) ->
            emails.emailChanged(instance.getData().userId()).ifPresent(mail::sendEmailChanged));
  }
}
