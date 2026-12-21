package dev.manish.dishpatch.printing.infrastructure;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Reads the printing settings and, when printing is on, connects to the printers' broker. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PrintingSettings.class)
class PrintingConfiguration {

  /** The broker connection, only when {@code dishpatch.printing.enabled} is true. */
  @Bean
  @ConditionalOnBooleanProperty("dishpatch.printing.enabled")
  MqttPrinterConnection mqttPrinterConnection(
      PrintingSettings settings, PrinterSightings sightings) {
    return new MqttPrinterConnection(settings, sightings::record);
  }
}
