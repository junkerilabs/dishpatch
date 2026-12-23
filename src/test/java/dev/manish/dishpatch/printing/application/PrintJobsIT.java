package dev.manish.dishpatch.printing.application;

import static dev.manish.dishpatch.printing.infrastructure.MosquittoContainer.OTHER_PRINTER;
import static dev.manish.dishpatch.printing.infrastructure.MosquittoContainer.PRINTER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.awaitility.Awaitility.await;

import com.hivemq.client.mqtt.MqttClient;
import com.hivemq.client.mqtt.MqttGlobalPublishFilter;
import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.mqtt3.Mqtt3BlockingClient;
import com.hivemq.client.mqtt.mqtt3.Mqtt3BlockingClient.Mqtt3Publishes;
import com.hivemq.client.mqtt.mqtt3.exceptions.Mqtt3ConnAckException;
import dev.manish.dishpatch.printing.domain.PrintOutcome;
import dev.manish.dishpatch.printing.infrastructure.FakePrinter;
import dev.manish.dishpatch.printing.infrastructure.MosquittoContainer;
import dev.manish.dishpatch.printing.infrastructure.MqttPrinterConnection;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.TestData;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Print jobs through a real Mosquitto broker to a fake printer that answers with recorded replies.
 */
@Testcontainers
class PrintJobsIT {

  @Container static final MosquittoContainer BROKER = new MosquittoContainer();

  private static final String COMMAND_TOPIC = "Prn" + PRINTER;
  private static final byte[] DOCUMENT = "\u001b@Hello\r\n".getBytes(StandardCharsets.US_ASCII);

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private MqttPrinterConnection connection;

  private PrintJobs printJobs(Duration ackTimeout, int maxAttempts) {
    PrintingSettings settings = BROKER.settings(ackTimeout, maxAttempts);
    connection = new MqttPrinterConnection(settings, message -> {}, cpuId -> true);
    connection.start();
    await().atMost(Duration.ofSeconds(10)).until(connection::isConnected);
    return new PrintJobs(connection, settings, meters, Clock.systemUTC());
  }

  @AfterEach
  void disconnect() {
    if (connection != null) {
      connection.stop();
    }
  }

  @Test
  void print_printerConfirms_isPrintedAtQos2WithTheDocument() {
    PrintJobs jobs = printJobs(Duration.ofSeconds(5), 3);
    try (FakePrinter printer =
        new FakePrinter(
            BROKER, PRINTER, (n, ticket) -> List.of(reply(3, ticket), reply(4, ticket)))) {

      PrintOutcome outcome = jobs.print(COMMAND_TOPIC, DOCUMENT);

      assertThat(outcome).isEqualTo(PrintOutcome.PRINTED);
      assertThat(printer.jobs())
          .singleElement()
          .satisfies(job -> {
            assertThat(job.qos()).isEqualTo(MqttQos.EXACTLY_ONCE);
            assertThat(job.replyTopic()).isEqualTo("PrintSuccess");
            assertThat(job.contentHex()).isEqualTo(HexFormat.of().formatHex(DOCUMENT));
          });
    }
    assertThat(meters.counter("dishpatch.printing.jobs", "outcome", "printed").count())
        .isEqualTo(1);
  }

  @Test
  void print_eachJob_getsItsOwnTicketId() {
    PrintJobs jobs = printJobs(Duration.ofSeconds(5), 3);
    try (FakePrinter printer =
        new FakePrinter(BROKER, PRINTER, (n, ticket) -> List.of(reply(4, ticket)))) {

      jobs.print(COMMAND_TOPIC, DOCUMENT);
      jobs.print(COMMAND_TOPIC, DOCUMENT);

      assertThat(printer.jobs()).extracting(FakePrinter.Job::ticketId).doesNotHaveDuplicates();
    }
  }

  @Test
  void print_noReceiptConfirmed_resendsTheSameTicket() {
    // Long enough that the reply to the second attempt always lands before a third would start.
    PrintJobs jobs = printJobs(Duration.ofSeconds(2), 3);
    try (FakePrinter printer =
        new FakePrinter(
            BROKER,
            PRINTER,
            (n, ticket) -> n == 1 ? List.of() : List.of(reply(3, ticket), reply(4, ticket)))) {

      PrintOutcome outcome = jobs.print(COMMAND_TOPIC, DOCUMENT);

      assertThat(outcome).isEqualTo(PrintOutcome.PRINTED);
      assertThat(printer.jobs()).hasSize(2);
      assertThat(printer.jobs().get(0).ticketId()).isEqualTo(printer.jobs().get(1).ticketId());
    }
  }

  @Test
  void print_resendDiscardedAsDuplicate_waitsForTheFirstAttempt() {
    PrintJobs jobs = printJobs(Duration.ofMillis(700), 3);
    try (FakePrinter printer =
        new FakePrinter(
            BROKER,
            PRINTER,
            (n, ticket) -> n == 1 ? List.of() : List.of(reply(8, ticket), reply(4, ticket)))) {

      assertThat(jobs.print(COMMAND_TOPIC, DOCUMENT)).isEqualTo(PrintOutcome.PRINTED);
    }
  }

  @Test
  void print_receivedButNeverPrinted_isNotSentAgain() {
    PrintJobs jobs = printJobs(Duration.ofMillis(700), 3);
    try (FakePrinter printer =
        new FakePrinter(BROKER, PRINTER, (n, ticket) -> List.of(reply(3, ticket)))) {

      assertThat(jobs.print(COMMAND_TOPIC, DOCUMENT)).isEqualTo(PrintOutcome.RECEIVED_NOT_PRINTED);
      assertThat(printer.jobs()).hasSize(1);
    }
  }

  @Test
  void print_receivedWhenNoTimeIsLeft_isNotPrinted() {
    PrintingSettings settings = BROKER.settings(Duration.ofSeconds(5), 1);
    connection = new MqttPrinterConnection(settings, message -> {}, cpuId -> true);
    connection.start();
    await().atMost(Duration.ofSeconds(10)).until(connection::isConnected);
    // Every reading of this clock is an hour after the last, so the deadline has always passed.
    Clock jumping =
        new Clock() {
          private final AtomicReference<Instant> now =
              new AtomicReference<>(Instant.parse("2026-12-19T12:00:00Z"));

          @Override
          public ZoneId getZone() {
            return ZoneOffset.UTC;
          }

          @Override
          public Clock withZone(ZoneId zone) {
            return this;
          }

          @Override
          public Instant instant() {
            return now.updateAndGet(previous -> previous.plus(Duration.ofHours(1)));
          }
        };
    PrintJobs jobs = new PrintJobs(connection, settings, meters, jumping);
    try (FakePrinter printer =
        new FakePrinter(
            BROKER, PRINTER, (n, ticket) -> List.of(reply(3, ticket), reply(4, ticket)))) {

      assertThat(jobs.print(COMMAND_TOPIC, DOCUMENT)).isEqualTo(PrintOutcome.RECEIVED_NOT_PRINTED);
    }
  }

  @Test
  void print_printerDropsTheJob_reportsWhy() {
    PrintJobs jobs = printJobs(Duration.ofSeconds(5), 3);
    try (FakePrinter printer =
        new FakePrinter(BROKER, PRINTER, (n, ticket) -> List.of(reply(n == 1 ? 5 : 8, ticket)))) {

      assertThat(jobs.print(COMMAND_TOPIC, DOCUMENT)).isEqualTo(PrintOutcome.TIMED_OUT);
      assertThat(jobs.print(COMMAND_TOPIC, DOCUMENT)).isEqualTo(PrintOutcome.DISCARDED);
    }
  }

  @Test
  void print_noPrinterListening_isNotReceivedAfterEveryAttempt() {
    PrintJobs jobs = printJobs(Duration.ofMillis(300), 2);

    assertThat(jobs.print("PrnNOBODY", DOCUMENT)).isEqualTo(PrintOutcome.NOT_RECEIVED);
    assertThat(meters.counter("dishpatch.printing.jobs", "outcome", "not_received").count())
        .isEqualTo(1);
  }

  @Test
  void print_documentTooLarge_sendsNothing() {
    PrintJobs jobs = printJobs(Duration.ofSeconds(1), 1);
    try (FakePrinter printer = new FakePrinter(BROKER, PRINTER, (n, ticket) -> List.of())) {
      byte[] huge = new byte[20_000];

      assertThatExceptionOfType(DomainException.class)
          .isThrownBy(() -> jobs.print(COMMAND_TOPIC, huge));
      assertThat(printer.jobs()).isEmpty();
    }
  }

  @Test
  void print_otherTrafficOnTheReplyTopic_isIgnored() {
    PrintJobs jobs = printJobs(Duration.ofSeconds(5), 1);
    try (FakePrinter printer =
        new FakePrinter(
            BROKER,
            PRINTER,
            (n, ticket) ->
                List.of(
                    "not a printer message",
                    "2;[%s];9820;-70;35;20261219".formatted(PRINTER),
                    reply(4, "another-ticket"),
                    reply(4, ticket)))) {

      assertThat(jobs.print(COMMAND_TOPIC, DOCUMENT)).isEqualTo(PrintOutcome.PRINTED);
    }
  }

  @Test
  void broker_printerAccount_readsOnlyItsOwnCommandTopic() throws InterruptedException {
    Mqtt3BlockingClient printer = printerClient(PRINTER);
    Mqtt3BlockingClient worker = workerClient();
    try (Mqtt3Publishes received = printer.publishes(MqttGlobalPublishFilter.ALL)) {
      printer.subscribeWith().topicFilter("Prn" + OTHER_PRINTER).qos(MqttQos.EXACTLY_ONCE).send();
      printer.subscribeWith().topicFilter(COMMAND_TOPIC).qos(MqttQos.EXACTLY_ONCE).send();

      worker
          .publishWith()
          .topic("Prn" + OTHER_PRINTER)
          .qos(MqttQos.EXACTLY_ONCE)
          .payload(DOCUMENT)
          .send();
      worker.publishWith().topic(COMMAND_TOPIC).qos(MqttQos.EXACTLY_ONCE).payload(DOCUMENT).send();

      assertThat(received.receive(5, TimeUnit.SECONDS))
          .hasValueSatisfying(
              publish -> assertThat(publish.getTopic().toString()).isEqualTo(COMMAND_TOPIC));
      assertThat(received.receive(1, TimeUnit.SECONDS)).isEmpty();
    } finally {
      printer.disconnect();
      worker.disconnect();
    }
  }

  @Test
  void broker_anonymousClient_isRefused() {
    Mqtt3BlockingClient anonymous =
        MqttClient.builder()
            .useMqttVersion3()
            .serverHost(BROKER.getHost())
            .serverPort(BROKER.getMappedPort(1883))
            .buildBlocking();

    assertThatExceptionOfType(Mqtt3ConnAckException.class).isThrownBy(anonymous::connect);
  }

  @Test
  void connection_brokerUnreachable_jobsAreNotReceivedAndStopIsSafe() {
    PrintingSettings unreachable =
        new PrintingSettings(
            true,
            "127.0.0.1",
            1,
            false,
            "w",
            "p",
            "PrintSuccess",
            "heartbeat",
            Duration.ofMillis(300),
            1,
            Duration.ofSeconds(90));
    MqttPrinterConnection offline =
        new MqttPrinterConnection(unreachable, message -> {}, cpuId -> true);
    offline.start();
    PrintJobs jobs = new PrintJobs(offline, unreachable, meters, Clock.systemUTC());

    assertThat(jobs.print(COMMAND_TOPIC, DOCUMENT)).isEqualTo(PrintOutcome.NOT_RECEIVED);
    assertThat(offline.isConnected()).isFalse();
    assertThat(offline.isRunning()).isTrue();
    offline.stop();
    assertThat(offline.isRunning()).isFalse();
  }

  @Test
  void connection_interruptedCaller_givesUpWithoutWaiting() {
    printJobs(Duration.ofSeconds(5), 1);
    try (MqttPrinterConnection.Replies replies = connection.expect("t-1")) {
      Thread.currentThread().interrupt();
      assertThat(replies.next(Duration.ofSeconds(5))).isEmpty();
      assertThat(Thread.interrupted()).isTrue();

      Thread.currentThread().interrupt();
      assertThat(connection.publish(COMMAND_TOPIC, DOCUMENT)).isFalse();
      assertThat(Thread.interrupted()).isTrue();
    }
  }

  @Test
  void connection_wrongPassword_keepsRetryingWithoutConnecting() {
    PrintingSettings wrong =
        new PrintingSettings(
            true,
            BROKER.getHost(),
            BROKER.getMappedPort(1883),
            false,
            MosquittoContainer.WORKER,
            TestData.password(),
            "PrintSuccess",
            "heartbeat",
            Duration.ofMillis(300),
            1,
            Duration.ofSeconds(90));
    MqttPrinterConnection refused = new MqttPrinterConnection(wrong, message -> {}, cpuId -> true);
    refused.start();
    try {
      await()
          .during(Duration.ofSeconds(1))
          .atMost(Duration.ofSeconds(3))
          .until(() -> !refused.isConnected());
    } finally {
      refused.stop();
    }
  }

  private static Mqtt3BlockingClient printerClient(String printerId) {
    Mqtt3BlockingClient client =
        MqttClient.builder()
            .useMqttVersion3()
            .serverHost(BROKER.getHost())
            .serverPort(BROKER.getMappedPort(1883))
            .buildBlocking();
    client
        .connectWith()
        .simpleAuth()
        .username(printerId)
        .password(MosquittoContainer.PRINTER_PASSWORD.getBytes(StandardCharsets.UTF_8))
        .applySimpleAuth()
        .send();
    return client;
  }

  private static Mqtt3BlockingClient workerClient() {
    Mqtt3BlockingClient client =
        MqttClient.builder()
            .useMqttVersion3()
            .serverHost(BROKER.getHost())
            .serverPort(BROKER.getMappedPort(1883))
            .buildBlocking();
    client
        .connectWith()
        .simpleAuth()
        .username(MosquittoContainer.WORKER)
        .password(MosquittoContainer.WORKER_PASSWORD.getBytes(StandardCharsets.UTF_8))
        .applySimpleAuth()
        .send();
    return client;
  }

  private static String reply(int type, String ticketId) {
    String ticket = type == 3 ? ticketId + "-Received" : ticketId;
    return "%d;[%s];9800;%s".formatted(type, PRINTER, ticket);
  }
}
