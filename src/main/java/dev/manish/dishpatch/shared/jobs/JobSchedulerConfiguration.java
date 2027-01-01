package dev.manish.dishpatch.shared.jobs;

import com.github.kagkarlsson.scheduler.Scheduler;
import com.github.kagkarlsson.scheduler.boot.config.DbSchedulerOverrides;
import com.github.kagkarlsson.scheduler.boot.config.DbSchedulerProperties;
import com.github.kagkarlsson.scheduler.serializer.Jackson3Serializer;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.util.concurrent.Executors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Adjusts the scheduler that db-scheduler's Spring Boot starter builds from the {@code
 * db-scheduler.*} settings.
 *
 * <p>Two defaults are replaced. Task data is stored as JSON rather than with Java serialization, so
 * stored tasks survive class changes and reading them can never run arbitrary code. Tasks run on
 * virtual threads, as all other work does (CONTRIBUTING, Concurrency), while {@code
 * db-scheduler.threads} still caps how many run at once, so jobs cannot take every database
 * connection from requests.
 */
@Configuration(proxyBeanMethods = false)
public class JobSchedulerConfiguration {

  /**
   * Overrides applied when the starter builds the scheduler. The scheduler shuts the executor down
   * when it stops.
   *
   * @param properties the starter's {@code db-scheduler.*} settings
   * @return the executor and serializer the scheduler uses
   */
  @Bean
  DbSchedulerOverrides dbSchedulerOverrides(DbSchedulerProperties properties) {
    return DbSchedulerOverrides.builder()
        .executorService(
            Executors.newFixedThreadPool(
                properties.getThreads(), Thread.ofVirtual().name("job-", 0).factory()))
        .serializer(new Jackson3Serializer())
        .build();
  }

  /**
   * Restores the request id, the trace and the tenant of tasks whose data carries them.
   *
   * @param observations records a span for each task run
   * @return the interceptor the starter adds to the scheduler
   */
  @Bean
  TaskContextInterceptor taskContextInterceptor(ObservationRegistry observations) {
    return new TaskContextInterceptor(observations);
  }

  /**
   * Starts tasks that are due now right after the transaction that scheduled them.
   *
   * @param scheduler the scheduler to wake
   * @param clock the time source
   * @return the listener the starter adds to the scheduler
   */
  @Bean
  StartAfterCommit startAfterCommit(ObjectProvider<Scheduler> scheduler, Clock clock) {
    return new StartAfterCommit(scheduler, clock);
  }

  /**
   * Logs one line for every finished task run.
   *
   * @return the listener the starter adds to the scheduler
   */
  @Bean
  JobRunLogger jobRunLogger() {
    return new JobRunLogger();
  }
}
