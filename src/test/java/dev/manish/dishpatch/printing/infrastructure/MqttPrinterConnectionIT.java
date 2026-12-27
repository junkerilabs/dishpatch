package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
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

  /** KAN-210: a restaurant's broker that moved is found again, at an address checked anew. */
  @Test
  void ownBrokerThatMoved_isLookedUpAgainBeforeReconnecting() {
    try (MosquittoContainer first = new MosquittoContainer()) {
      first.start();
      AtomicReference<MosquittoContainer> current = new AtomicReference<>(first);
      MqttPrinterConnection connection =
          new MqttPrinterConnection(
              first.settings(Duration.ofSeconds(1), 1),
              message -> {},
              PrinterSenders.claimedOnly(cpuId -> true),
              () ->
                  new InetSocketAddress(
                      current.get().getHost(), current.get().getMappedPort(1883)));
      connection.start();
      try {
        connection.awaitFirstSubscription(Duration.ofSeconds(10));
        assertThat(connection.isSubscribed()).isTrue();

        current.set(BROKER);
        first.stop();

        await().atMost(Duration.ofSeconds(5)).until(() -> !connection.isSubscribed());
        await().atMost(Duration.ofSeconds(30)).until(connection::isSubscribed);
      } finally {
        connection.stop();
      }
    }
  }
}
