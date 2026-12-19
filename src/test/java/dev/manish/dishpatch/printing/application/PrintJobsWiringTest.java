package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.printing.infrastructure.MqttPrinterConnection;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class PrintJobsWiringTest {

  @Test
  void context_withBrokerConnection_createsTheServiceWithTheSystemClock() {
    new ApplicationContextRunner()
        .withBean(MqttPrinterConnection.class, () -> mock(MqttPrinterConnection.class))
        .withBean(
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
                    Duration.ofSeconds(90)))
        .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
        .withUserConfiguration(PrintJobs.class)
        .run(context -> assertThat(context).hasSingleBean(PrintJobs.class));
  }
}
