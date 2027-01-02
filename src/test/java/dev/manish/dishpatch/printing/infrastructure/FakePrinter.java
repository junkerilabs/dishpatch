package dev.manish.dishpatch.printing.infrastructure;

import com.hivemq.client.mqtt.MqttClient;
import com.hivemq.client.mqtt.MqttGlobalPublishFilter;
import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.mqtt3.Mqtt3BlockingClient;
import com.hivemq.client.mqtt.mqtt3.Mqtt3ClientBuilder;
import com.hivemq.client.mqtt.mqtt3.message.publish.Mqtt3Publish;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;

/**
 * Stands in for a cloud printer: signs in with its own account, reads its command topic, and
 * answers each job with the recorded replies the test chooses. Replies use the formats from the
 * Cloud Printer User Manual V2, section 8.2.
 */
public final class FakePrinter implements AutoCloseable {

  /** A job as the printer read it, with its ESC/POS content in hex. */
  public record Job(String replyTopic, String ticketId, String contentHex, MqttQos qos) {}

  private final String printerId;
  private final Mqtt3BlockingClient client;
  private final List<Job> jobs = new CopyOnWriteArrayList<>();
  // Held while the answers to a job go out, so closing never cuts one off.
  private final Lock answering = new ReentrantLock();
  private boolean closed;

  /**
   * Where and how a printer signs in to its broker.
   *
   * @param host the broker's host
   * @param port its port
   * @param password the printer account's password; the account is the printer's id
   * @param tls whether to connect over TLS, trusting the JVM's certificate authorities as the
   *     application does
   */
  public record Broker(String host, int port, String password, boolean tls) {

    /** A test broker's plain listener, with the shared printer password. */
    static Broker of(MosquittoContainer broker) {
      return new Broker(
          broker.getHost(), broker.getMappedPort(1883), MosquittoContainer.PRINTER_PASSWORD, false);
    }
  }

  /**
   * Connects to a test broker and starts answering.
   *
   * @param answers for the n-th job (counted from 1) and its ticket id, the payloads to publish on
   *     the job's reply topic, in order
   */
  public FakePrinter(
      MosquittoContainer broker,
      String printerId,
      BiFunction<Integer, String, List<String>> answers) {
    this(Broker.of(broker), printerId, answers);
  }

  /**
   * Connects to any broker, such as staging's over TLS, and starts answering.
   *
   * @param broker where to sign in
   * @param printerId the printer's id, which is also its broker account
   * @param answers for the n-th job (counted from 1) and its ticket id, the payloads to publish on
   *     the job's reply topic, in order
   */
  public FakePrinter(
      Broker broker, String printerId, BiFunction<Integer, String, List<String>> answers) {
    this.printerId = printerId;
    Mqtt3ClientBuilder builder =
        MqttClient.builder()
            .useMqttVersion3()
            .identifier("fake-" + printerId)
            .serverHost(broker.host())
            .serverPort(broker.port());
    if (broker.tls()) {
      builder = builder.sslWithDefaultConfig();
    }
    this.client = builder.buildBlocking();
    client
        .toAsync()
        .publishes(
            MqttGlobalPublishFilter.SUBSCRIBED,
            publish -> {
              answering.lock();
              try {
                if (!closed) {
                  answer(publish, answers);
                }
              } finally {
                answering.unlock();
              }
            });
    client
        .connectWith()
        .simpleAuth()
        .username(printerId)
        .password(broker.password().getBytes(StandardCharsets.UTF_8))
        .applySimpleAuth()
        .send();
    client.subscribeWith().topicFilter("Prn" + printerId).qos(MqttQos.EXACTLY_ONCE).send();
  }

  /** A recorded reply of the given type for a ticket, as this printer sends it. */
  public String reply(int type, String ticketId) {
    String ticket = type == 3 ? ticketId + "-Received" : ticketId;
    return "%d;[%s];9800;%s".formatted(type, printerId, ticket);
  }

  /** Publishes a heartbeat with the given status on the heartbeat topic, as the printer does. */
  public void heartbeat(String state) {
    client
        .publishWith()
        .topic("heartbeat")
        .qos(MqttQos.AT_MOST_ONCE)
        .payload(
            "2;[%s];%s;-61;35;2026-12-19 12:00:00"
                .formatted(printerId, state)
                .getBytes(StandardCharsets.US_ASCII))
        .send();
  }

  /** Publishes any payload on a topic as this printer, for traffic a real printer never sends. */
  public void send(String topic, String payload) {
    client
        .publishWith()
        .topic(topic)
        .qos(MqttQos.AT_MOST_ONCE)
        .payload(payload.getBytes(StandardCharsets.US_ASCII))
        .send();
  }

  /** The jobs read so far. */
  public List<Job> jobs() {
    return List.copyOf(jobs);
  }

  /**
   * Hangs up once the last answer is out. An answer that is cut off fails on the client's own
   * thread, and Awaitility then fails whichever test waits next.
   */
  @Override
  public void close() {
    answering.lock();
    try {
      closed = true;
    } finally {
      answering.unlock();
    }
    client.disconnect();
  }

  private void answer(Mqtt3Publish publish, BiFunction<Integer, String, List<String>> answers) {
    Job job = read(publish);
    jobs.add(job);
    for (String payload : answers.apply(jobs.size(), job.ticketId())) {
      client
          .publishWith()
          .topic(job.replyTopic().isEmpty() ? "PrintSuccess" : job.replyTopic())
          .qos(MqttQos.AT_LEAST_ONCE)
          .payload(payload.getBytes(StandardCharsets.US_ASCII))
          .send();
    }
  }

  /** Splits a frame into reply topic, ticket id and content. */
  private static Job read(Mqtt3Publish publish) {
    byte[] frame = publish.getPayloadAsBytes();
    int topicEnd = indexOfZero(frame, 1);
    int ticketEnd = indexOfZero(frame, topicEnd + 1);
    return new Job(
        new String(frame, 1, topicEnd - 1, StandardCharsets.US_ASCII),
        new String(frame, topicEnd + 1, ticketEnd - topicEnd - 1, StandardCharsets.US_ASCII),
        HexFormat.of().formatHex(frame, ticketEnd + 1, frame.length),
        publish.getQos());
  }

  private static int indexOfZero(byte[] bytes, int from) {
    for (int i = from; i < bytes.length; i++) {
      if (bytes[i] == 0) {
        return i;
      }
    }
    throw new IllegalArgumentException("frame field is not terminated");
  }
}
