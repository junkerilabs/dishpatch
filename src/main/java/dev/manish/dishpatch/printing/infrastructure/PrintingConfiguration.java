package dev.manish.dishpatch.printing.infrastructure;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import tools.jackson.databind.json.JsonMapper;

/** Reads the printing settings and, when printing is on, connects to the printers' broker. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PrintingSettings.class)
class PrintingConfiguration {

  /**
   * The broker connection, only when {@code dishpatch.printing.enabled} is true. Under the {@code
   * prod} profile it refuses to start without TLS (KAN-270), whatever overrides the default: the
   * worker's broker password and every order on a ticket would cross the network in the clear.
   * Gauges show whether it is subscribed, how full its listener queue is and how much printer
   * traffic its bounds dropped (KAN-272).
   */
  @Bean
  @ConditionalOnBooleanProperty("dishpatch.printing.enabled")
  MqttPrinterConnection mqttPrinterConnection(
      PrintingSettings settings,
      PrinterSightings sightings,
      Environment environment,
      MeterRegistry meters) {
    if (!settings.tls() && environment.matchesProfiles("prod")) {
      throw new IllegalStateException(
          "dishpatch.printing.tls (MQTT_TLS) must stay true under the prod profile");
    }
    MqttPrinterConnection connection =
        new MqttPrinterConnection(settings, sightings::record, sightings::isClaimed);
    Gauge.builder("dishpatch.printer.broker.subscribed", connection, c -> c.isSubscribed() ? 1 : 0)
        .description("1 while the reply and heartbeat subscriptions are in place")
        .register(meters);
    Gauge.builder("dishpatch.printer.messages.queued", connection, c -> c.queuedMessages())
        .description("Printer messages waiting for the status listener")
        .register(meters);
    Gauge.builder("dishpatch.printer.messages.dropped", connection, c -> c.droppedMessages())
        .description("Printer messages dropped by the size, rate and queue bounds since start")
        .register(meters);
    return connection;
  }

  /**
   * Printer accounts on the platform broker that change while it runs (KAN-293), only when printing
   * is on.
   */
  @Bean
  @ConditionalOnBooleanProperty("dishpatch.printing.enabled")
  BrokerAccounts brokerAccounts(PrintingSettings settings, JsonMapper json) {
    return new BrokerAccounts(settings, json);
  }
}
