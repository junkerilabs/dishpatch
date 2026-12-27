package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.support.TestData;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

class PrintingConfigurationTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withBean(PrinterSightings.class, () -> mock(PrinterSightings.class))
          .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
          .withBean(JsonMapper.class, JsonMapper::shared)
          .withUserConfiguration(PrintingConfiguration.class);

  @Test
  void context_printingOff_createsNoBrokerConnection() {
    runner.run(context -> {
      assertThat(context).hasSingleBean(PrintingSettings.class);
      assertThat(context).doesNotHaveBean(MqttPrinterConnection.class);
      assertThat(context).doesNotHaveBean(BrokerAccounts.class);
    });
  }

  @Test
  void context_printingOn_createsTheBrokerConnection() {
    runner
        .withPropertyValues(
            "dishpatch.printing.enabled=true",
            "dishpatch.printing.host=localhost",
            "dishpatch.printing.port=1",
            "dishpatch.printing.tls=false",
            "dishpatch.printing.username=worker",
            "dishpatch.printing.password=" + TestData.password())
        .run(context -> {
          assertThat(context).hasSingleBean(MqttPrinterConnection.class);
          assertThat(context).hasSingleBean(BrokerAccounts.class);
          // Not started, so not subscribed, with nothing queued or dropped (KAN-272).
          MeterRegistry meters = context.getBean(MeterRegistry.class);
          assertThat(meters.get("dishpatch.printer.broker.subscribed").gauge().value()).isZero();
          assertThat(meters.get("dishpatch.printer.messages.queued").gauge().value()).isZero();
          assertThat(meters.get("dishpatch.printer.messages.dropped").gauge().value()).isZero();
        });
  }

  @Test
  void context_prodProfile_printingWithoutTls_failsToStart() {
    runner
        .withInitializer(context -> context.getEnvironment().setActiveProfiles("prod"))
        .withPropertyValues(
            "dishpatch.printing.enabled=true",
            "dishpatch.printing.host=localhost",
            "dishpatch.printing.tls=false",
            "dishpatch.printing.username=worker",
            "dishpatch.printing.password=" + TestData.password())
        .run(context ->
            assertThat(context)
                .getFailure()
                .rootCause()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MQTT_TLS"));
  }

  @Test
  void context_prodProfile_printingWithTls_createsTheBrokerConnection() {
    runner
        .withInitializer(context -> context.getEnvironment().setActiveProfiles("prod"))
        .withPropertyValues(
            "dishpatch.printing.enabled=true",
            "dishpatch.printing.host=localhost",
            "dishpatch.printing.port=1",
            "dishpatch.printing.tls=true",
            "dishpatch.printing.username=worker",
            "dishpatch.printing.password=" + TestData.password())
        .run(context -> assertThat(context).hasSingleBean(MqttPrinterConnection.class));
  }

  /**
   * KAN-210: production never connects to a restaurant's broker without TLS or inside its network.
   */
  @Test
  void context_prodProfile_unsafeOwnBrokers_failsToStart() {
    runner
        .withInitializer(context -> context.getEnvironment().setActiveProfiles("prod"))
        .withPropertyValues("dishpatch.printing.own-brokers.allow-unsafe=true")
        .run(context ->
            assertThat(context)
                .getFailure()
                .rootCause()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("allow-unsafe"));
  }

  @Test
  void context_invalidReplyTopic_failsToStart() {
    runner
        .withPropertyValues("dishpatch.printing.reply-topic=replies/#")
        .run(context ->
            assertThat(context)
                .getFailure()
                .rootCause()
                .isInstanceOf(BindValidationException.class));
  }
}
