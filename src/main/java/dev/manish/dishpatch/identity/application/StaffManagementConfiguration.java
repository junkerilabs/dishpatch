package dev.manish.dishpatch.identity.application;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.identity.AccountMail;
import dev.manish.dishpatch.identity.application.AccountEmails.UserEmail;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Wires staff management and the invitation email. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InvitationProperties.class)
class StaffManagementConfiguration {

  private static final Clock CLOCK = Clock.systemUTC();

  /**
   * The staff management use cases.
   *
   * @param users the user table
   * @param tokens invitation tokens, counted for the email caps
   * @param invitations the invitation email caps
   * @param emails schedules the invitation email
   * @param passwordEncoder hashes an invited account's random starting password
   * @param events publishes audit events
   * @return the use cases
   */
  @Bean
  StaffManagement staffManagement(
      UserRepository users,
      PasswordResetTokenRepository tokens,
      InvitationProperties invitations,
      AccountEmails emails,
      PasswordEncoder passwordEncoder,
      ApplicationEventPublisher events) {
    return new StaffManagement(users, tokens, invitations, emails, passwordEncoder, events, CLOCK);
  }

  /**
   * Sends an invitation: issues a fresh token and emails it, retried with backoff.
   *
   * @param emails issues the token and builds the email
   * @param mail sends it
   * @param invitations the invitation page and link lifetime
   * @return the task
   */
  @Bean
  OneTimeTask<UserEmail> invitationEmailTask(
      PasswordEmails emails, AccountMail mail, InvitationProperties invitations) {
    return Tasks.oneTime(AccountEmails.INVITATION)
        .onFailure(SideEffectRetries.<UserEmail>retryThenKeep())
        .execute((instance, context) ->
            emails
                .issueInvitation(instance.getData().userId(), invitations)
                .ifPresent(mail::sendInvitation));
  }
}
