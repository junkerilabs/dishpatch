package dev.manish.dishpatch.shared.jobs;

import com.github.kagkarlsson.scheduler.boot.config.DbSchedulerStarter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * What the API role leaves to the worker role (KAN-174, ADR 0004). The profiles {@code api} and
 * {@code worker} split one instance's work in two; without either, a process does both. The rest of
 * the split is settings, in {@code application.yml}.
 */
@Configuration(proxyBeanMethods = false)
public class ApiRoleConfiguration {

  /** The profile of a process that only serves requests. */
  static final String API = "api";

  /** The profile of a process that only runs background tasks. */
  static final String WORKER = "worker";

  private static final Logger LOG = LoggerFactory.getLogger(ApiRoleConfiguration.class);

  /**
   * Leaves the scheduler built but never started, in place of the starter's own bean. Requests
   * still schedule tasks through it, in their transactions, and a worker picks them up. Switching
   * {@code db-scheduler.enabled} off instead would take away the client they schedule with.
   *
   * @return the starter that starts nothing
   */
  @Bean
  @Profile(API)
  DbSchedulerStarter leaveTasksToWorker() {
    return () -> LOG.info("API role: background tasks run on the worker");
  }

  /**
   * Stops a process given both roles, whose settings would contradict each other.
   *
   * @return never
   */
  @Bean
  @Profile(API + " & " + WORKER)
  Object oneRoleOnly() {
    throw new IllegalStateException(
        "Activate the api or the worker profile, or neither to run both roles in one process");
  }
}
