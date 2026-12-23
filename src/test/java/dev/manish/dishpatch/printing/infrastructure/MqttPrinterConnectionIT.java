package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The broker connection's lifecycle against a real Mosquitto broker. */
@Testcontainers
class MqttPrinterConnectionIT {

  @Container static final MosquittoContainer BROKER = new MosquittoContainer();

  @Test
  void connect_succeedingAfterStop_closesTheConnectionAgain() {
    MqttPrinterConnection connection =
        new MqttPrinterConnection(
            BROKER.settings(Duration.ofSeconds(1), 1), message -> {}, cpuId -> true);
    // Not running, as after a stop: a connect attempt still under way at shutdown now succeeds.
    connection.connect();

    await().atMost(Duration.ofSeconds(5)).until(() -> !connection.isConnected());
    await()
        .during(Duration.ofSeconds(1))
        .atMost(Duration.ofSeconds(2))
        .until(() -> !connection.isConnected());
    assertThat(connection.isRunning()).isFalse();
  }

  @Test
  void start_connectsAndStaysConnectedUntilStopped() {
    MqttPrinterConnection connection =
        new MqttPrinterConnection(
            BROKER.settings(Duration.ofSeconds(1), 1), message -> {}, cpuId -> true);
    connection.start();
    try {
      await().atMost(Duration.ofSeconds(10)).until(connection::isConnected);
      await()
          .during(Duration.ofSeconds(1))
          .atMost(Duration.ofSeconds(2))
          .until(connection::isConnected);
    } finally {
      connection.stop();
    }

    await().atMost(Duration.ofSeconds(5)).until(() -> !connection.isConnected());
  }
}
