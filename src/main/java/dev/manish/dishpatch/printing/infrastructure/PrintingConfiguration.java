package dev.manish.dishpatch.printing.infrastructure;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Reads the printing settings and, when printing is on, connects to the printers' broker. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PrintingSettings.class)
class PrintingConfiguration {

  /**
   * The broker connection, only when {@code dishpatch.printing.enabled} is true. Under the {@code
   * prod} profile it refuses to start without TLS (KAN-270), whatever overrides the default: the
   * worker's broker password and every order on a ticket would cross the network in the clear.
   */
  @Bean
  @ConditionalOnBooleanProperty("dishpatch.printing.enabled")
  MqttPrinterConnection mqttPrinterConnection(
      PrintingSettings settings, PrinterSightings sightings, Environment environment) {
    if (!settings.tls() && environment.matchesProfiles("prod")) {
      throw new IllegalStateException(
          "dishpatch.printing.tls (MQTT_TLS) must stay true under the prod profile");
    }
    return new MqttPrinterConnection(settings, sightings::record);
  }
}
