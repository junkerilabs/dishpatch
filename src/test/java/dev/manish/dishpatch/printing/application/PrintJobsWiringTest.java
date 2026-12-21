package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.printing.infrastructure.MqttPrinterConnection;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class PrintJobsWiringTest {

  @Test
  void context_withBrokerConnection_createsTheServiceWithTheSystemClock() {
    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      TestPropertyValues.of("dishpatch.printing.enabled=true").applyTo(context);
      context.registerBean(MqttPrinterConnection.class, () -> mock(MqttPrinterConnection.class));
      context.registerBean(
          PrintingSettings.class,
          () ->
              new PrintingSettings(
                  false,
                  "",
                  1883,
                  false,
                  "",
                  "",
                  "PrintSuccess",
                  "heartbeat",
                  Duration.ofSeconds(1),
                  1,
                  Duration.ofSeconds(90)));
      context.registerBean(MeterRegistry.class, SimpleMeterRegistry::new);
      context.register(PrintJobs.class);
      context.refresh();

      assertThat(context.getBeansOfType(PrintJobs.class)).hasSize(1);
    }
  }
}
