package dev.manish.dishpatch.identity.application;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.identity.AccountMail;
import dev.manish.dishpatch.identity.application.AccountEmails.UserEmail;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.UnverifiedAccountRows;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import dev.manish.dishpatch.shared.ratelimit.DatabaseBuckets;
import dev.manish.dishpatch.shared.security.ManagedLocations;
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
   * @param invitations the invitation email caps
   * @param emails schedules the invitation email
   * @param passwordEncoder hashes an invited account's random starting password
   * @param events publishes audit events
   * @param unverifiedAccounts tells whether an unconfirmed account already holds a customer's data
   * @param managedLocations reads the locations a manager, and the person they act on, work at
   * @param authenticators resets a person's second sign-in step
   * @param buckets counts invitations against their caps, for every instance together
   * @param employees keeps people who have a PIN when their invitation is withdrawn
   * @return the use cases
   */
  @Bean
  StaffManagement staffManagement(
      UserRepository users,
      InvitationProperties invitations,
      AccountEmails emails,
      PasswordEncoder passwordEncoder,
      ApplicationEventPublisher events,
      UnverifiedAccountRows unverifiedAccounts,
      ManagedLocations managedLocations,
      StaffAuthenticators authenticators,
      DatabaseBuckets buckets,
      Employees employees) {
    return new StaffManagement(
        users,
        invitations,
        emails,
        passwordEncoder,
        events,
        CLOCK,
        unverifiedAccounts,
        managedLocations,
        authenticators,
        buckets,
        employees);
  }

  /**
   * Employees added with a name and a PIN (KAN-495).
   *
   * @param users the user table
   * @param locations where each person works
   * @param pins saves the PINs
   * @param links ends an invitation link
   * @param passwordEncoder hashes the random password an employee's account holds
   * @param events publishes audit events
   * @return the use cases
   */
  @Bean
  Employees employees(
      UserRepository users,
      StaffLocations locations,
      StaffPins pins,
      PasswordResetTokenRepository links,
      PasswordEncoder passwordEncoder,
      ApplicationEventPublisher events) {
    return new Employees(users, locations, pins, links, passwordEncoder, events, CLOCK);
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
