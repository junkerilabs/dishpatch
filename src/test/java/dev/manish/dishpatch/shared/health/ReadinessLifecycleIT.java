package dev.manish.dishpatch.shared.health;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.DishpatchApplication;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Starts and stops the whole application, because the readiness changes at startup and shutdown
 * come from the application's own lifecycle, which a cached test context never goes through.
 */
class ReadinessLifecycleIT {

  @Test
  void readiness_acrossTheLifecycle_isUpOnlyBetweenStartupAndShutdown() {
    List<Status> readinessWhileStarting = new CopyOnWriteArrayList<>();
    List<ReadinessState> readinessEvents = new CopyOnWriteArrayList<>();

    ConfigurableApplicationContext context =
        new SpringApplicationBuilder(
                DishpatchApplication.class, PostgresContainerConfiguration.class)
            .properties("server.port=0")
            .listeners((ApplicationEvent event) -> {
              if (event instanceof ApplicationStartedEvent started) {
                readinessWhileStarting.add(readiness(started.getApplicationContext()));
              } else if (event instanceof AvailabilityChangeEvent<?> change
                  && change.getState() instanceof ReadinessState state) {
                readinessEvents.add(state);
              }
            })
            .run();
    Status readinessOnceStarted = readiness(context);
    context.close();

    assertThat(readinessWhileStarting).containsExactly(Status.OUT_OF_SERVICE);
    assertThat(readinessOnceStarted).isEqualTo(Status.UP);
    assertThat(readinessEvents)
        .as("readiness changes, the last one during shutdown")
        .containsExactly(ReadinessState.ACCEPTING_TRAFFIC, ReadinessState.REFUSING_TRAFFIC);
  }

  private static Status readiness(ConfigurableApplicationContext context) {
    HealthIndicator indicator =
        context.getBean("readinessStateHealthIndicator", HealthIndicator.class);
    return indicator.health().getStatus();
  }
}
