package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;

import com.github.benmanes.caffeine.cache.Ticker;
import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.mqtt3.message.publish.Mqtt3Publish;
import dev.manish.dishpatch.printing.domain.PrinterMessage;
import dev.manish.dishpatch.support.TestData;
import io.github.bucket4j.TimeMeter;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** The connection without a broker; the broker tests are in PrintJobsIT. */
class MqttPrinterConnectionTest {

  private static PrintingSettings settings(boolean tls) {
    return new PrintingSettings(
        true,
        "localhost",
        1,
        tls,
        "worker",
        TestData.password(),
        "PrintSuccess",
        "heartbeat",
        Duration.ofMillis(200),
        1,
        Duration.ofSeconds(90));
  }

  @Test
  void constructor_withTls_doesNotConnectUntilStarted() {
    MqttPrinterConnection connection =
        new MqttPrinterConnection(settings(true), message -> {}, cpuId -> true);

    assertThat(connection.isRunning()).isFalse();
    assertThat(connection.isConnected()).isFalse();
  }

  @Test
  void subscribe_notConnected_logsInsteadOfFailing() {
    MqttPrinterConnection connection = connection(message -> {});

    assertThatNoException().isThrownBy(connection::subscribe);
    assertThat(connection.isSubscribed()).isFalse();
    assertThat(connection.queuedMessages()).isZero();
  }

  private static MqttPrinterConnection connection(Consumer<PrinterMessage> listener) {
    return new MqttPrinterConnection(settings(false), listener, cpuId -> true);
  }

  private static Mqtt3Publish publish(String topic, String payload) {
    return Mqtt3Publish.builder()
        .topic(topic)
        .qos(MqttQos.AT_LEAST_ONCE)
        .payload(payload.getBytes(StandardCharsets.UTF_8))
        .build();
  }

  /**
   * Sends a heartbeat from a claimed printer and waits until the listener has it. The listener
   * hears messages in arrival order, so anything sent before it has been handled by then.
   */
  private static void barrier(MqttPrinterConnection connection, List<PrinterMessage> heard) {
    connection.onMessage(publish("heartbeat", "2;[BARRIER];9800"));
    await()
        .atMost(Duration.ofSeconds(5))
        .until(() -> heard.stream().anyMatch(m -> m.printerId().equals("BARRIER")));
  }

  /** A gate whose budgets never refill while a test sends, so counts are exact. */
  private static PrinterMessageGate stoppedClockGate() {
    TimeMeter stopped =
        new TimeMeter() {
          @Override
          public long currentTimeNanos() {
            return Duration.ofDays(1).toNanos();
          }

          @Override
          public boolean isWallClockBased() {
            return false;
          }
        };
    return new PrinterMessageGate(id -> true, stopped, Ticker.systemTicker());
  }

  private static List<String> printersHeard(List<PrinterMessage> heard) {
    return heard.stream()
        .map(PrinterMessage::printerId)
        .filter(id -> !id.equals("BARRIER"))
        .toList();
  }

  @Test
  void onMessage_fromClaimedPrinter_reachesTheListenerAndTheWaitingJob() throws Exception {
    List<PrinterMessage> heard = new CopyOnWriteArrayList<>();
    MqttPrinterConnection connection = connection(heard::add);
    try (MqttPrinterConnection.Replies replies = connection.expect("ticket-1")) {
      connection.onMessage(publish("PrintSuccess", "4;[PRINTER1];9800;ticket-1"));
      connection.onMessage(publish("heartbeat", "2;[PRINTER1];9800"));

      assertThat(replies.next(Duration.ofSeconds(2)))
          .get()
          .extracting(PrinterMessage::type)
          .isEqualTo(PrinterMessage.Type.PRINTED);
      barrier(connection, heard);
      assertThat(printersHeard(heard)).containsExactly("PRINTER1", "PRINTER1");
    }
  }

  @Test
  void onMessage_fromAnUnclaimedId_isIgnored_butItsJobStillGetsTheReply() throws Exception {
    List<PrinterMessage> heard = new CopyOnWriteArrayList<>();
    MqttPrinterConnection connection =
        new MqttPrinterConnection(settings(false), heard::add, "BARRIER"::equals);
    try (MqttPrinterConnection.Replies replies = connection.expect("ticket-1")) {
      connection.onMessage(publish("heartbeat", "2;[STRANGER];9800"));
      connection.onMessage(publish("PrintSuccess", "4;[STRANGER];9800;ticket-1"));

      // A waiting job always matches its own ticket id; only status writes need a claimed id.
      assertThat(replies.next(Duration.ofSeconds(2))).isPresent();
      barrier(connection, heard);
      assertThat(printersHeard(heard)).isEmpty();
      // A printer that is still being set up is expected traffic, not a drop.
      assertThat(connection.droppedMessages()).isZero();
    }
  }

  @Test
  void onMessage_oversizedOrEmptyOrMalformed_isDroppedAndCounted() throws Exception {
    List<PrinterMessage> heard = new CopyOnWriteArrayList<>();
    MqttPrinterConnection connection = connection(heard::add);

    connection.onMessage(publish("heartbeat", "2;[PRINTER1];" + "9".repeat(2_000)));
    connection.onMessage(publish("heartbeat", ""));
    connection.onMessage(publish("heartbeat", "not a printer message"));

    barrier(connection, heard);
    assertThat(printersHeard(heard)).isEmpty();
    assertThat(connection.queuedMessages()).isZero();
    assertThat(connection.droppedMessages()).isEqualTo(1);
  }

  @Test
  void onMessage_pastThePlatformBudget_isDropped() {
    List<PrinterMessage> heard = new CopyOnWriteArrayList<>();
    MqttPrinterConnection connection =
        new MqttPrinterConnection(settings(false), heard::add, stoppedClockGate());

    for (int i = 0; i < PrinterMessageGate.MESSAGES_PER_SECOND + 50; i++) {
      connection.onMessage(publish("heartbeat", "9;[PRINTER1];9800"));
    }

    assertThat(connection.droppedMessages()).isEqualTo(50);
  }

  @Test
  void onMessage_moreRepliesThanJobCanUse_dropsTheSurplus() {
    MqttPrinterConnection connection = connection(message -> {});
    try (MqttPrinterConnection.Replies replies = connection.expect("ticket-1")) {
      for (int i = 0; i < MqttPrinterConnection.MAX_REPLIES_PER_JOB + 4; i++) {
        connection.onMessage(publish("PrintSuccess", "4;[PRINTER1];9800;ticket-1"));
      }

      assertThat(connection.droppedMessages()).isEqualTo(4);
    }
  }

  @Test
  void onMessage_whenTheListenerFails_isLoggedNotThrown_andLaterMessagesArrive() {
    AtomicInteger calls = new AtomicInteger();
    MqttPrinterConnection connection =
        connection(message -> {
          calls.incrementAndGet();
          throw new IllegalStateException("database down");
        });

    assertThatNoException()
        .isThrownBy(() -> connection.onMessage(publish("heartbeat", "2;[PRINTER1];9800")));
    connection.onMessage(publish("heartbeat", "2;[PRINTER2];9800"));

    await().atMost(Duration.ofSeconds(5)).untilAtomic(calls, equalTo(2));
  }

  @Test
  void onMessage_whenTheClaimedLookupFails_isDroppedAndCounted_notThrown() {
    List<PrinterMessage> heard = new CopyOnWriteArrayList<>();
    MqttPrinterConnection connection =
        new MqttPrinterConnection(
            settings(false),
            heard::add,
            cpuId -> {
              if (cpuId.equals("PRINTER1")) {
                throw new IllegalStateException("database down");
              }
              return true;
            });

    assertThatNoException()
        .isThrownBy(() -> connection.onMessage(publish("heartbeat", "2;[PRINTER1];9800")));

    barrier(connection, heard);
    assertThat(printersHeard(heard)).isEmpty();
    assertThat(connection.droppedMessages()).isEqualTo(1);
  }

  @Test
  void onMessage_chattyPrinter_pastItsStatusBudget_isDroppedAndCounted() {
    List<PrinterMessage> heard = new CopyOnWriteArrayList<>();
    MqttPrinterConnection connection =
        new MqttPrinterConnection(settings(false), heard::add, stoppedClockGate());
    int extra = 5;

    for (int i = 0; i < PrinterMessageGate.SIGHTINGS_PER_MINUTE + extra; i++) {
      connection.onMessage(publish("heartbeat", "2;[PRINTER1];9800"));
    }

    barrier(connection, heard);
    assertThat(printersHeard(heard)).hasSize((int) PrinterMessageGate.SIGHTINGS_PER_MINUTE);
    assertThat(connection.droppedMessages()).isEqualTo(extra);
  }

  @Test
  void onMessage_whenTheListenerQueueIsFull_dropsInsteadOfBlocking() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    MqttPrinterConnection connection =
        connection(message -> {
          try {
            release.await();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        });
    try {
      // One message holds the listener thread, the queue fills, the rest are dropped. Twenty
      // printers take turns, so none reaches its own status budget.
      int sent = MqttPrinterConnection.MAX_QUEUED_MESSAGES + 10;
      for (int i = 0; i < sent; i++) {
        connection.onMessage(publish("heartbeat", "2;[P%d];9800".formatted(i % 20)));
      }

      assertThat(connection.queuedMessages()).isEqualTo(MqttPrinterConnection.MAX_QUEUED_MESSAGES);
      assertThat(connection.droppedMessages()).isEqualTo(9);
    } finally {
      release.countDown();
    }
  }

  /** Senders that start as the test says and remember each printer that moved (KAN-293). */
  private static class FakeSenders implements PrinterSenders {
    private final Map<String, Sender> senders = new ConcurrentHashMap<>();
    private final List<String> moved = new CopyOnWriteArrayList<>();

    FakeSenders with(String cpuId, Sender sender) {
      senders.put(cpuId, sender);
      return this;
    }

    @Override
    public Sender lookup(String cpuId) {
      return senders.getOrDefault(cpuId, Sender.SHARED_TOPICS);
    }

    @Override
    public void reportsOnOwnTopics(String cpuId) {
      moved.add(cpuId);
      senders.put(cpuId, Sender.OWN_TOPICS);
    }
  }

  @Test
  void onMessage_onItsOwnTopic_reachesTheListener_andRecordsTheMove() {
    List<PrinterMessage> heard = new CopyOnWriteArrayList<>();
    FakeSenders senders = new FakeSenders();
    MqttPrinterConnection connection =
        new MqttPrinterConnection(settings(false), heard::add, senders);

    connection.onMessage(publish("heartbeat/PRINTER1", "2;[PRINTER1];9800"));

    barrier(connection, heard);
    assertThat(printersHeard(heard)).containsExactly("PRINTER1");
    assertThat(senders.moved).containsExactly("PRINTER1");
  }

  @Test
  void onMessage_whenRecordingTheMoveFails_theNextMessageOnItsOwnTopicTriesAgain() {
    List<PrinterMessage> heard = new CopyOnWriteArrayList<>();
    AtomicInteger attempts = new AtomicInteger();
    PrinterSenders failingOnce =
        new FakeSenders() {
          @Override
          public void reportsOnOwnTopics(String cpuId) {
            if (attempts.incrementAndGet() == 1) {
              throw new IllegalStateException("database down");
            }
            super.reportsOnOwnTopics(cpuId);
          }
        };
    MqttPrinterConnection connection =
        new MqttPrinterConnection(settings(false), heard::add, failingOnce);

    connection.onMessage(publish("heartbeat/PRINTER1", "2;[PRINTER1];9800"));
    barrier(connection, heard);
    connection.onMessage(publish("heartbeat/PRINTER1", "2;[PRINTER1];9801"));
    barrier(connection, heard);

    assertThat(attempts).hasValue(2);
  }

  @Test
  void onMessage_onItsOwnTopic_namingAnotherPrinter_isDropped() {
    List<PrinterMessage> heard = new CopyOnWriteArrayList<>();
    FakeSenders senders = new FakeSenders();
    MqttPrinterConnection connection =
        new MqttPrinterConnection(settings(false), heard::add, senders);

    connection.onMessage(publish("heartbeat/PRINTER1", "2;[PRINTER2];9800"));
    connection.onMessage(publish("PrintSuccess/PRINTER1", "2;[PRINTER2];9800"));

    barrier(connection, heard);
    assertThat(printersHeard(heard)).isEmpty();
    assertThat(senders.moved).isEmpty();
    assertThat(connection.droppedMessages()).isEqualTo(2);
  }

  @Test
  void onMessage_onSharedTopic_forPrinterOnItsOwnTopics_isDropped() {
    List<PrinterMessage> heard = new CopyOnWriteArrayList<>();
    FakeSenders senders = new FakeSenders().with("PRINTER1", PrinterSenders.Sender.OWN_TOPICS);
    MqttPrinterConnection connection =
        new MqttPrinterConnection(settings(false), heard::add, senders);

    connection.onMessage(publish("heartbeat", "2;[PRINTER1];9800"));
    connection.onMessage(publish("heartbeat/PRINTER1", "2;[PRINTER1];9800"));

    barrier(connection, heard);
    assertThat(printersHeard(heard)).containsExactly("PRINTER1");
    assertThat(connection.droppedMessages()).isEqualTo(1);
  }

  @Test
  void onMessage_onSharedTopic_forPrinterThatJustMoved_isDroppedBeforeTheNextLookup() {
    List<PrinterMessage> heard = new CopyOnWriteArrayList<>();
    MqttPrinterConnection connection =
        new MqttPrinterConnection(settings(false), heard::add, new FakeSenders());

    connection.onMessage(publish("PrintSuccess/PRINTER1", "2;[PRINTER1];9800"));
    connection.onMessage(publish("heartbeat", "2;[PRINTER1];9800"));

    barrier(connection, heard);
    assertThat(printersHeard(heard)).containsExactly("PRINTER1");
    assertThat(connection.droppedMessages()).isEqualTo(1);
  }

  @Test
  void onMessage_jobReplyOnSharedTopic_stillReachesTheJob_forPrinterOnItsOwnTopics()
      throws Exception {
    FakeSenders senders = new FakeSenders().with("PRINTER1", PrinterSenders.Sender.OWN_TOPICS);
    MqttPrinterConnection connection =
        new MqttPrinterConnection(settings(false), message -> {}, senders);

    try (MqttPrinterConnection.Replies replies = connection.expect("ticket-1")) {
      connection.onMessage(publish("PrintSuccess", "4;[PRINTER1];9800;ticket-1"));

      assertThat(replies.next(Duration.ofSeconds(1))).isPresent();
    }
  }

  @Test
  void ownTopicOf_readsTheIdOnlyFromPrintersOwnReplyOrHeartbeatTopic() {
    MqttPrinterConnection connection = connection(message -> {});

    assertThat(connection.ownTopicOf("heartbeat/PRINTER1")).isEqualTo("PRINTER1");
    assertThat(connection.ownTopicOf("PrintSuccess/PRINTER1")).isEqualTo("PRINTER1");
    assertThat(connection.ownTopicOf("heartbeat")).isNull();
    assertThat(connection.ownTopicOf("heartbeat/a/b")).isNull();
    assertThat(connection.ownTopicOf("heartbeats/PRINTER1")).isNull();
  }

  @Test
  void expect_pastTheWaitingCap_stillReturnsRepliesThatTimeOut() {
    MqttPrinterConnection connection = connection(message -> {});
    List<MqttPrinterConnection.Replies> waiting = new ArrayList<>();
    for (int i = 0; i < MqttPrinterConnection.MAX_WAITING_JOBS + 2; i++) {
      waiting.add(connection.expect("ticket-" + i));
    }
    connection.onMessage(publish("PrintSuccess", "4;[PRINTER1];9800;ticket-129"));

    assertThat(waiting.getLast().next(Duration.ofMillis(10))).isEmpty();
    waiting.forEach(MqttPrinterConnection.Replies::close);
  }

  @Test
  void expect_atTheCap_stillServesTicketAlreadyWaiting() {
    MqttPrinterConnection connection = connection(message -> {});
    List<MqttPrinterConnection.Replies> waiting = new ArrayList<>();
    for (int i = 0; i < MqttPrinterConnection.MAX_WAITING_JOBS; i++) {
      waiting.add(connection.expect("ticket-" + i));
    }
    // A retry of a ticket already waiting is not a new job, so the cap does not refuse it.
    waiting.add(connection.expect("ticket-0"));
    connection.onMessage(publish("PrintSuccess", "4;[PRINTER1];9800;ticket-0"));

    assertThat(waiting.getLast().next(Duration.ofSeconds(1))).isPresent();
    waiting.forEach(MqttPrinterConnection.Replies::close);
  }

  @Test
  void publish_whenNotConnected_returnsFalse() {
    MqttPrinterConnection connection = connection(message -> {});

    assertThat(connection.publish("PrnPRINTER1", new byte[] {1})).isFalse();
  }

  @Test
  void connect_whenTheBrokerRefuses_returnsInsteadOfThrowing() {
    MqttPrinterConnection connection = connection(message -> {});

    assertThatNoException().isThrownBy(connection::connect);
    assertThat(connection.isConnected()).isFalse();
  }

  @Test
  void connected_afterStop_doesNotSubscribe() {
    MqttPrinterConnection connection = connection(message -> {});
    connection.stop();

    assertThatNoException().isThrownBy(connection::onConnected);
    assertThat(connection.isSubscribed()).isFalse();
    assertThat(connection.isRunning()).isFalse();
  }
}
