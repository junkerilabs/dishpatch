package dev.manish.dishpatch.printing.infrastructure;

import static dev.manish.dishpatch.printing.infrastructure.MosquittoContainer.PRINTER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.printing.domain.PrinterMessage;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Every printer message, heartbeats included, reaches the connection's listener through a real
 * Mosquitto broker (KAN-139).
 */
@Testcontainers
class PrinterMessagesIT {

  @Container static final MosquittoContainer BROKER = new MosquittoContainer();

  private MqttPrinterConnection connection;

  private void connect(java.util.function.Consumer<PrinterMessage> listener) {
    connection = new MqttPrinterConnection(BROKER.settings(Duration.ofSeconds(5), 1), listener);
    connection.start();
    await().atMost(Duration.ofSeconds(10)).until(connection::isConnected);
  }

  @AfterEach
  void disconnect() {
    connection.stop();
  }

  @Test
  void heartbeat_reachesTheListenerWithItsStatus() {
    List<PrinterMessage> seen = new CopyOnWriteArrayList<>();
    connect(seen::add);

    try (FakePrinter printer = new FakePrinter(BROKER, PRINTER, (n, ticket) -> List.of())) {
      // The broker may take a moment to apply the subscriptions after the connect.
      await()
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(() -> {
            printer.heartbeat("9821");
            assertThat(seen)
                .contains(new PrinterMessage(PrinterMessage.Type.HEARTBEAT, PRINTER, "9821", ""));
          });
    }
  }

  @Test
  void messages_reachTheListenerInTheOrderTheyArrived_evenWhenSomeTakeLonger() {
    List<String> states = new CopyOnWriteArrayList<>();
    connect(message -> {
      int n = Integer.parseInt(message.state(), 16);
      if (n % 2 == 0) {
        // An even message takes longer, as a slow database write would.
        sleep(20);
      }
      states.add(message.state());
    });

    try (FakePrinter printer = new FakePrinter(BROKER, PRINTER, (n, ticket) -> List.of())) {
      await()
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(() -> {
            printer.heartbeat("ffff");
            assertThat(states).contains("ffff");
          });
      List<String> sent = new ArrayList<>();
      for (int n = 0; n < 20; n++) {
        String state = "%04x".formatted(n);
        sent.add(state);
        printer.heartbeat(state);
      }

      await()
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(
              () -> assertThat(states.stream().filter(sent::contains).toList()).isEqualTo(sent));
    }
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Test
  void listenerFailure_isLogged_andLaterMessagesStillArrive() {
    AtomicInteger calls = new AtomicInteger();
    connect(message -> {
      calls.incrementAndGet();
      throw new IllegalStateException("database down");
    });

    try (FakePrinter printer = new FakePrinter(BROKER, PRINTER, (n, ticket) -> List.of())) {
      await()
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(() -> {
            printer.heartbeat("9800");
            assertThat(calls).hasValueGreaterThanOrEqualTo(2);
          });
    }
    assertThat(connection.isConnected()).isTrue();
  }
}
