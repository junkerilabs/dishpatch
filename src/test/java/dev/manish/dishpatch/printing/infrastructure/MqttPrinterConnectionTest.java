package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;

import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.mqtt3.message.publish.Mqtt3Publish;
import dev.manish.dishpatch.printing.domain.PrinterMessage;
import dev.manish.dishpatch.support.TestData;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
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
    MqttPrinterConnection connection = new MqttPrinterConnection(settings(true), message -> {});

    assertThat(connection.isRunning()).isFalse();
    assertThat(connection.isConnected()).isFalse();
  }

  @Test
  void subscribe_notConnected_logsInsteadOfFailing() {
    MqttPrinterConnection connection = new MqttPrinterConnection(settings(false), message -> {});

    assertThatNoException().isThrownBy(connection::subscribe);
    assertThat(connection.isSubscribed()).isFalse();
    assertThat(connection.queuedMessages()).isZero();
  }

  private static Mqtt3Publish publish(String topic, String payload) {
    return Mqtt3Publish.builder()
        .topic(topic)
        .qos(MqttQos.AT_LEAST_ONCE)
        .payload(payload.getBytes(StandardCharsets.UTF_8))
        .build();
  }

  private static void awaitMessages(List<PrinterMessage> heard, int count) throws Exception {
    for (int i = 0; i < 100 && heard.size() < count; i++) {
      Thread.sleep(10);
    }
  }

  @Test
  void onMessage_fromTheAuthenticatedPrinter_reachesTheListenerAndTheWaitingJob() throws Exception {
    List<PrinterMessage> heard = new CopyOnWriteArrayList<>();
    MqttPrinterConnection connection = new MqttPrinterConnection(settings(false), heard::add);
    try (MqttPrinterConnection.Replies replies = connection.expect("ticket-1")) {
      connection.onMessage(publish("PrintSuccess/PRINTER1", "4;[PRINTER1];9800;ticket-1"));
      connection.onMessage(publish("heartbeat/PRINTER1", "2;[PRINTER1];9800"));

      assertThat(replies.next(Duration.ofSeconds(2)))
          .get()
          .extracting(PrinterMessage::type)
          .isEqualTo(PrinterMessage.Type.PRINTED);
      awaitMessages(heard, 2);
      assertThat(heard).extracting(PrinterMessage::printerId).containsOnly("PRINTER1");
    }
  }

  @Test
  void onMessage_namingAnotherPrinter_isDroppedSoItCannotSilenceThatPrinter() throws Exception {
    List<PrinterMessage> heard = new CopyOnWriteArrayList<>();
    MqttPrinterConnection connection = new MqttPrinterConnection(settings(false), heard::add);

    // PRINTER2's authenticated topic, but the payload names PRINTER1 (KAN-272).
    connection.onMessage(publish("heartbeat/PRINTER2", "2;[PRINTER1];9800"));
    connection.onMessage(publish("heartbeat/PRINTER1", "2;[PRINTER1];9800"));

    awaitMessages(heard, 1);
    Thread.sleep(100);
    assertThat(heard).hasSize(1);
  }

  @Test
  void onMessage_onUnexpectedOrOversizedOrEmptyTraffic_isDropped() throws Exception {
    List<PrinterMessage> heard = new CopyOnWriteArrayList<>();
    MqttPrinterConnection connection = new MqttPrinterConnection(settings(false), heard::add);

    connection.onMessage(publish("heartbeat", "2;[PRINTER1];9800"));
    connection.onMessage(publish("heartbeat/PRINTER1/extra", "2;[PRINTER1];9800"));
    connection.onMessage(publish("other/PRINTER1", "2;[PRINTER1];9800"));
    connection.onMessage(publish("heartbeat/PRINTER1", "2;[PRINTER1];" + "9".repeat(2_000)));
    connection.onMessage(publish("heartbeat/PRINTER1", ""));
    connection.onMessage(publish("heartbeat/PRINTER1", "not a printer message"));

    Thread.sleep(150);
    assertThat(heard).isEmpty();
    assertThat(connection.queuedMessages()).isZero();
  }

  @Test
  void onMessage_whenTheListenerFails_isLoggedNotThrown() throws Exception {
    MqttPrinterConnection connection =
        new MqttPrinterConnection(
            settings(false),
            message -> {
              throw new IllegalStateException("database down");
            });

    assertThatNoException()
        .isThrownBy(() -> connection.onMessage(publish("heartbeat/PRINTER1", "2;[PRINTER1];9800")));
    Thread.sleep(150);
  }

  @Test
  void expect_pastTheWaitingCap_stillReturnsRepliesThatTimeOut() {
    MqttPrinterConnection connection = new MqttPrinterConnection(settings(false), message -> {});
    List<MqttPrinterConnection.Replies> waiting = new java.util.ArrayList<>();
    for (int i = 0; i < 130; i++) {
      waiting.add(connection.expect("ticket-" + i));
    }

    assertThat(waiting.getLast().next(Duration.ofMillis(10))).isEmpty();
    waiting.forEach(MqttPrinterConnection.Replies::close);
  }

  @Test
  void publish_whenNotConnected_returnsFalse() {
    MqttPrinterConnection connection = new MqttPrinterConnection(settings(false), message -> {});

    assertThat(connection.publish("PrnPRINTER1", new byte[] {1})).isFalse();
  }

  @Test
  void connect_whenTheBrokerRefuses_returnsInsteadOfThrowing() {
    MqttPrinterConnection connection = new MqttPrinterConnection(settings(false), message -> {});

    assertThatNoException().isThrownBy(connection::connect);
    assertThat(connection.isConnected()).isFalse();
  }

  @Test
  void connected_afterStop_doesNotSubscribe() {
    MqttPrinterConnection connection = new MqttPrinterConnection(settings(false), message -> {});
    connection.stop();

    assertThatNoException().isThrownBy(connection::onConnected);
    assertThat(connection.isSubscribed()).isFalse();
    assertThat(connection.isRunning()).isFalse();
  }
}
