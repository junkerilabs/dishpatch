package dev.manish.dishpatch.identity.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.identity.OperatorAlertMail;
import dev.manish.dishpatch.identity.application.OperatorInvitations.OperatorInvitation;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Wires operator invitations (KAN-321). The email task depends only on {@link
 * OperatorInvitationEmails} and {@link OperatorAlertMail}, never on {@link SchedulerClient},
 * because db-scheduler builds its scheduler from the task beans.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OperatorInvitationProperties.class)
public class OperatorInvitationConfiguration {

  /**
   * Invites operators and takes their passwords.
   *
   * @param operators the operator table
   * @param lifecycle checks the acting administrator
   * @param passwordPolicy the rules a new password must meet
   * @param passwordEncoder hashes passwords
   * @param properties the console page and link lifetime
   * @param scheduler db-scheduler's client
   * @param events where audit events are published
   * @param transactions runs each action's writes
   * @param clock the application's clock
   * @return the use cases
   */
  @Bean
  @SuppressWarnings("ParameterNumber") // skipcq: JAVA-R1000 the use case's collaborators
  OperatorInvitations operatorInvitations(
      OperatorRepository operators,
      OperatorLifecycle lifecycle,
      PasswordPolicy passwordPolicy,
      PasswordEncoder passwordEncoder,
      OperatorInvitationProperties properties,
      SchedulerClient scheduler,
      ApplicationEventPublisher events,
      TransactionTemplate transactions,
      Clock clock) {
    return new OperatorInvitations(
        operators,
        lifecycle,
        passwordPolicy,
        passwordEncoder,
        properties,
        scheduler,
        events,
        transactions,
        clock);
  }

  /**
   * Issues the links when their email tasks run.
   *
   * @param operators the operator table
   * @param properties the console page and link lifetime
   * @param clock the application's clock
   * @return the builder
   */
  @Bean
  OperatorInvitationEmails operatorInvitationEmails(
      OperatorRepository operators, OperatorInvitationProperties properties, Clock clock) {
    return new OperatorInvitationEmails(operators, properties, clock);
  }

  /**
   * Emails a new operator a fresh link, retried with backoff.
   *
   * @param emails issues the link and builds the email
   * @param mail sends it
   * @return the task
   */
  @Bean
  OneTimeTask<OperatorInvitation> operatorInvitationEmailTask(
      OperatorInvitationEmails emails, OperatorAlertMail mail) {
    return Tasks.oneTime(OperatorInvitations.TASK)
        .onFailure(SideEffectRetries.<OperatorInvitation>retryThenKeep())
        .execute((instance, context) ->
            emails.issue(instance.getData().operatorId()).ifPresent(mail::sendInvitation));
  }
}
