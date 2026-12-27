package dev.manish.dishpatch.printing.infrastructure;

import static dev.manish.dishpatch.printing.infrastructure.MosquittoContainer.OTHER_PRINTER;
import static dev.manish.dishpatch.printing.infrastructure.MosquittoContainer.PRINTER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.printing.domain.PrinterMessage;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;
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

  private void connect(Consumer<PrinterMessage> listener) {
    connect(listener, cpuId -> true);
  }

  private void connect(Consumer<PrinterMessage> listener, Predicate<String> claimed) {
    connection =
        new MqttPrinterConnection(BROKER.settings(Duration.ofSeconds(5), 1), listener, claimed);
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

  /** Waits until the subscriptions are in place: a heartbeat from PRINTER reaches the listener. */
  private static void awaitHeard(FakePrinter printer, List<PrinterMessage> seen) {
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> {
          printer.heartbeat("9821");
          assertThat(seen).extracting(PrinterMessage::printerId).contains(PRINTER);
        });
  }

  @Test
  void heartbeat_fromPrinterNotClaimed_neverReachesTheListener() {
    List<PrinterMessage> seen = new CopyOnWriteArrayList<>();
    connect(seen::add, PRINTER::equals);

    try (FakePrinter printer = new FakePrinter(BROKER, PRINTER, (n, ticket) -> List.of());
        FakePrinter other = new FakePrinter(BROKER, OTHER_PRINTER, (n, ticket) -> List.of())) {
      awaitHeard(printer, seen);
      other.heartbeat("9821");
      printer.heartbeat("9822");

      await()
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(() -> assertThat(seen).extracting(PrinterMessage::state).contains("9822"));
      assertThat(seen).extracting(PrinterMessage::printerId).containsOnly(PRINTER);
    }
  }

  @Test
  void printerOnItsOwnTopics_cantBeReportedForByAnotherPrinter() {
    List<PrinterMessage> seen = new CopyOnWriteArrayList<>();
    connection =
        new MqttPrinterConnection(
            BROKER.settings(Duration.ofSeconds(5), 1), seen::add, new MovingSenders());
    connection.start();
    await().atMost(Duration.ofSeconds(10)).until(connection::isConnected);

    try (FakePrinter printer = new FakePrinter(BROKER, PRINTER, (n, ticket) -> List.of());
        FakePrinter impostor = new FakePrinter(BROKER, OTHER_PRINTER, (n, ticket) -> List.of())) {
      String own = "2;[%s];9831".formatted(PRINTER);
      await()
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(() -> {
            printer.send("heartbeat/" + PRINTER, own);
            assertThat(seen).extracting(PrinterMessage::state).contains("9831");
          });

      // The broker refuses the first; the app no longer believes the second for this printer.
      impostor.send("heartbeat/" + PRINTER, "2;[%s];6666".formatted(PRINTER));
      impostor.send("heartbeat", "2;[%s];7777".formatted(PRINTER));
      printer.send("heartbeat/" + PRINTER, "2;[%s];9832".formatted(PRINTER));

      await()
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(() -> assertThat(seen).extracting(PrinterMessage::state).contains("9832"));
      assertThat(seen).extracting(PrinterMessage::state).doesNotContain("6666", "7777");
    }
  }

  /** Every printer is claimed and starts on the shared topics; a move is remembered. */
  private static final class MovingSenders implements PrinterSenders {
    private final Set<String> moved = ConcurrentHashMap.newKeySet();

    @Override
    public Sender lookup(String cpuId) {
      return moved.contains(cpuId) ? Sender.OWN_TOPICS : Sender.SHARED_TOPICS;
    }

    @Override
    public void reportsOnOwnTopics(String cpuId) {
      moved.add(cpuId);
    }
  }

  @Test
  void oversizedMessage_isDroppedAndCounted_andLaterMessagesStillArrive() {
    List<PrinterMessage> seen = new CopyOnWriteArrayList<>();
    connect(seen::add);

    try (FakePrinter printer = new FakePrinter(BROKER, PRINTER, (n, ticket) -> List.of())) {
      awaitHeard(printer, seen);
      printer.send("heartbeat", "2;[%s];%s".formatted(PRINTER, "9".repeat(2_000)));
      printer.heartbeat("9823");

      await()
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(() -> assertThat(seen).extracting(PrinterMessage::state).contains("9823"));
      assertThat(connection.droppedMessages()).isEqualTo(1);
    }
  }

  @Test
  void chattyPrinter_isCappedPerMinute_whileAnotherPrinterIsStillSeen() {
    List<PrinterMessage> seen = new CopyOnWriteArrayList<>();
    connect(seen::add);

    try (FakePrinter printer = new FakePrinter(BROKER, PRINTER, (n, ticket) -> List.of());
        FakePrinter chatty = new FakePrinter(BROKER, OTHER_PRINTER, (n, ticket) -> List.of())) {
      awaitHeard(printer, seen);
      for (int i = 0; i < 300; i++) {
        chatty.heartbeat("%04x".formatted(i));
      }
      printer.heartbeat("9824");

      await()
          .atMost(Duration.ofSeconds(10))
          .untilAsserted(() -> assertThat(seen).extracting(PrinterMessage::state).contains("9824"));
      assertThat(seen.stream().filter(m -> m.printerId().equals(OTHER_PRINTER)))
          .hasSizeLessThanOrEqualTo((int) PrinterMessageGate.SIGHTINGS_PER_MINUTE);
    }
  }
}
