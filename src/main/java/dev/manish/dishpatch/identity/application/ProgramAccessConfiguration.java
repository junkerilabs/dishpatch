package dev.manish.dishpatch.identity.application;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.identity.infrastructure.OutsideProgramRepository;
import dev.manish.dishpatch.identity.infrastructure.ProgramConnectionRepository;
import dev.manish.dishpatch.identity.infrastructure.ProgramSessionRows;
import dev.manish.dishpatch.identity.infrastructure.StaffSignInSettingsRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.AccessTokenProperties;
import dev.manish.dishpatch.shared.tenancy.TenantDirectory;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;

/** Wires outside programs' access (KAN-372) and its nightly cleanup. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ProgramAccessProperties.class)
class ProgramAccessConfiguration {

  /** The cleanup's name in {@code scheduled_tasks}. */
  static final String CLEANUP_TASK_NAME = "identity-program-access-cleanup";

  private static final Clock CLOCK = Clock.systemUTC();

  /**
   * The registered programs.
   *
   * @param programs the program table
   * @return the registrations
   */
  @Bean
  ProgramRegistrations programRegistrations(OutsideProgramRepository programs) {
    return new ProgramRegistrations(programs, CLOCK);
  }

  /**
   * Checks what programs ask for.
   *
   * @param registrations the programs
   * @param accessTokens names this API's public address
   * @return the checks
   */
  @Bean
  ProgramRequests programRequests(
      ProgramRegistrations registrations, AccessTokenProperties accessTokens) {
    return new ProgramRequests(registrations, accessTokens.issuer());
  }

  /**
   * Programs' sessions, for the authorization server.
   *
   * @param sessions the session table
   * @param programs the program table
   * @param tenants says whether a restaurant is served
   * @param events where audit events are published
   * @param transactions runs each change
   * @return the sessions
   */
  @Bean
  ProgramAuthorizations programAuthorizations(
      ProgramSessionRows sessions,
      OutsideProgramRepository programs,
      TenantDirectory tenants,
      ApplicationEventPublisher events,
      TransactionTemplate transactions) {
    return new ProgramAuthorizations(sessions, programs, tenants, events, transactions, CLOCK);
  }

  /**
   * The tokens programs get.
   *
   * @param accessTokens signs the access tokens
   * @return the generator
   */
  @Bean
  ProgramTokens programTokens(AccessTokenIssuer accessTokens) {
    return new ProgramTokens(accessTokens, CLOCK);
  }

  /**
   * Looks up whom a program's token stands for.
   *
   * @param sessions the connections
   * @return the lookup
   */
  @Bean
  ConnectedPrograms connectedPrograms(ProgramSessionRows sessions) {
    return new ConnectedPrograms(sessions);
  }

  /**
   * Letting programs in and taking it back.
   *
   * @param properties whether this installation has the feature
   * @param requests checks what programs ask for
   * @param connections the connection table
   * @param sessions the session table
   * @param programs the program table
   * @param settings where the restaurant's switch is kept
   * @param users the user table
   * @param events where audit events are published
   * @return the use cases
   */
  @Bean
  @SuppressWarnings("ParameterNumber") // skipcq: JAVA-R1000 the use case's collaborators
  ProgramAccess programAccess(
      ProgramAccessProperties properties,
      ProgramRequests requests,
      ProgramConnectionRepository connections,
      ProgramSessionRows sessions,
      OutsideProgramRepository programs,
      StaffSignInSettingsRepository settings,
      UserRepository users,
      ApplicationEventPublisher events) {
    return new ProgramAccess(
        properties, requests, connections, sessions, programs, settings, users, events, CLOCK);
  }

  /**
   * Removes what is no longer of use.
   *
   * @param sessions deletes the rows
   * @param transactions runs the deletes
   * @return the cleanup
   */
  @Bean
  ProgramAccessCleanup programAccessCleanup(
      ProgramSessionRows sessions, TransactionTemplate transactions) {
    return new ProgramAccessCleanup(sessions, transactions);
  }

  /**
   * The nightly cleanup, at 03:10 UTC, after the one for people's own tokens. db-scheduler runs it
   * on one instance.
   *
   * @param cleanup removes the rows
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> programAccessCleanupTask(ProgramAccessCleanup cleanup) {
    return Tasks.recurring(CLEANUP_TASK_NAME, Schedules.cron("0 10 3 * * *", ZoneOffset.UTC))
        .execute((instance, context) -> cleanup.run(Instant.now()));
  }
}
