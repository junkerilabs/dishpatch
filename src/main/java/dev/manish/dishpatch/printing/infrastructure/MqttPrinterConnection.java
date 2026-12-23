package dev.manish.dishpatch.printing.infrastructure;

import com.hivemq.client.mqtt.MqttClient;
import com.hivemq.client.mqtt.MqttGlobalPublishFilter;
import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.exceptions.MqttClientStateException;
import com.hivemq.client.mqtt.lifecycle.MqttClientDisconnectedContext;
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient;
import com.hivemq.client.mqtt.mqtt3.Mqtt3ClientBuilder;
import com.hivemq.client.mqtt.mqtt3.exceptions.Mqtt3SubAckException;
import com.hivemq.client.mqtt.mqtt3.message.publish.Mqtt3Publish;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterMessage;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * The application's connection to the printers' MQTT broker (MQTT 3.1.1, HiveMQ client). It
 * publishes job frames at QoS 2, as the printers require, hands each printer reply to whoever waits
 * for that ticket id, and passes every printer message, heartbeats included, to a listener that
 * keeps the printers' status. The client reconnects on its own and subscribes again on every
 * connect.
 */
public final class MqttPrinterConnection implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(MqttPrinterConnection.class);

  private final PrintingSettings settings;
  private final Consumer<PrinterMessage> listener;
  private final Mqtt3AsyncClient client;
  private final ConcurrentHashMap<String, BlockingQueue<PrinterMessage>> waiting =
      new ConcurrentHashMap<>();
  // Bounds (KAN-272). A real printer message is a few dozen bytes, a job gets a handful of
  // replies, and the listener queue holds minutes of honest traffic from every printer.
  static final int MAX_QUEUED_MESSAGES = 256;
  static final int MAX_REPLIES_PER_JOB = 16;
  static final int MAX_WAITING_JOBS = 128;
  static final int MAX_PAYLOAD_BYTES = 1_024;

  private final PrinterMessageGate gate;
  private final AtomicLong dropped = new AtomicLong();
  // At most one warning a minute about dropped traffic, so a flood cannot flood the log too.
  private final Bucket dropWarnings =
      Bucket.builder()
          .addLimit(
              Bandwidth.builder().capacity(1).refillIntervally(1, Duration.ofMinutes(1)).build())
          .build();
  // One thread, so the listener sees each printer's messages in the order they arrived and a
  // heartbeat never overwrites a later sign-off. The queue is bounded: when the listener cannot
  // keep up, new messages are dropped instead of growing memory without bound.
  private final ExecutorService messages =
      new ThreadPoolExecutor(
          1,
          1,
          0L,
          TimeUnit.MILLISECONDS,
          new ArrayBlockingQueue<>(MAX_QUEUED_MESSAGES),
          Thread.ofVirtual().name("printer-message").factory(),
          (task, executor) -> drop("the listener queue is full"));
  private volatile boolean running;
  private volatile boolean subscribed;

  /**
   * Builds the client; it connects when the application starts.
   *
   * @param settings the broker and topics
   * @param listener gets the messages of claimed printers, one at a time in arrival order, off the
   *     client's thread, so it may block; each printer's messages reach it at most {@link
   *     PrinterMessageGate#SIGHTINGS_PER_MINUTE} times a minute
   * @param claimed whether a CPU id belongs to a claimed printer; its answers are cached
   */
  public MqttPrinterConnection(
      PrintingSettings settings, Consumer<PrinterMessage> listener, Predicate<String> claimed) {
    this(settings, listener, new PrinterMessageGate(claimed));
  }

  /** Builds the client with a gate that tests control. */
  MqttPrinterConnection(
      PrintingSettings settings, Consumer<PrinterMessage> listener, PrinterMessageGate gate) {
    this.settings = settings;
    this.listener = listener;
    this.gate = gate;
    Mqtt3ClientBuilder builder =
        MqttClient.builder()
            .useMqttVersion3()
            .identifier("dishpatch-" + UUID.randomUUID())
            .serverHost(settings.host())
            .serverPort(settings.port())
            .automaticReconnectWithDefaultConfig()
            // Handled on a thread of its own: the listener runs on the client's I/O thread.
            .addConnectedListener(context -> Thread.ofVirtual().start(this::onConnected))
            .addDisconnectedListener(this::onDisconnected);
    if (settings.tls()) {
      builder = builder.sslWithDefaultConfig();
    }
    this.client =
        builder
            .simpleAuth()
            .username(settings.username())
            .password(settings.password().getBytes(StandardCharsets.UTF_8))
            .applySimpleAuth()
            .buildAsync();
    client.publishes(MqttGlobalPublishFilter.SUBSCRIBED, this::onMessage);
  }

  /**
   * Connects in the background, so the application starts even while the broker is down; the client
   * keeps retrying on its own.
   */
  @Override
  public void start() {
    running = true;
    Thread.ofVirtual().name("printer-broker-connect").start(this::connect);
  }

  /**
   * Disconnects; jobs waiting for a reply then time out. A disconnect alone does not end the
   * client's reconnect attempts, so the next failed attempt after a stop also cancels them.
   */
  @Override
  public void stop() {
    running = false;
    subscribed = false;
    try {
      client.toBlocking().disconnect();
    } catch (MqttClientStateException e) {
      log.debug("Printer broker was not connected at shutdown");
    }
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  /** Whether the broker connection is up right now. */
  public boolean isConnected() {
    return client.getState().isConnected();
  }

  /**
   * Whether the reply and heartbeat subscriptions are in place. Connected without subscribing means
   * jobs can be sent but no printer answer is ever seen, so the two are reported separately.
   */
  public boolean isSubscribed() {
    return subscribed;
  }

  /** Messages waiting for the listener; a growing queue means the listener cannot keep up. */
  public int queuedMessages() {
    return ((ThreadPoolExecutor) messages).getQueue().size();
  }

  /** Printer messages dropped by the bounds since start (KAN-272). */
  public long droppedMessages() {
    return dropped.get();
  }

  /**
   * Starts collecting the printer replies for one ticket id. Call it before publishing, so a fast
   * reply is not missed, and close it when the job has ended.
   */
  public Replies expect(String ticketId) {
    BlockingQueue<PrinterMessage> queue = new ArrayBlockingQueue<>(MAX_REPLIES_PER_JOB);
    if (!waiting.containsKey(ticketId) && waiting.size() >= MAX_WAITING_JOBS) {
      // Bounded (KAN-272): the job is not registered, so it ends as not received instead of
      // letting waiting jobs grow without bound. A ticket already waiting (a retry) is not new.
      log.warn("Too many print jobs waiting for replies; not collecting replies for {}", ticketId);
      return new Replies(ticketId, queue);
    }
    waiting.put(ticketId, queue);
    return new Replies(ticketId, queue);
  }

  /**
   * Publishes a frame to a printer's command topic at QoS 2 and waits until the broker has it.
   *
   * @return whether the broker took the frame within the acknowledgement timeout
   */
  public boolean publish(String commandTopic, byte[] frame) {
    try {
      client
          .publishWith()
          .topic(commandTopic)
          .qos(MqttQos.EXACTLY_ONCE)
          .payload(frame)
          .send()
          .get(settings.ackTimeout().toMillis(), TimeUnit.MILLISECONDS);
      return true;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    } catch (ExecutionException | TimeoutException e) {
      log.warn("Publishing a print job to {} failed: {}", commandTopic, e.getMessage());
      return false;
    }
  }

  /**
   * The first connect. It returns once connected, however many automatic retries that takes, and
   * fails only when the connection is stopped before it succeeds.
   */
  void connect() {
    try {
      client.toBlocking().connectWith().cleanSession(true).send();
    } catch (RuntimeException e) {
      // ConnectionFailedException and Mqtt3ConnAckException are the usual ends, but a broker (or
      // whatever answers on that port) can also drop the handshake with a disconnect exception;
      // none of them may escape the connect thread.
      log.debug("Stopped connecting to the printer broker: {}", e.getMessage());
    }
  }

  /** Logs a failed or lost connection while running; after a stop, ends the retries instead. */
  private void onDisconnected(MqttClientDisconnectedContext context) {
    subscribed = false;
    if (running) {
      log.warn(
          "Printer broker connection failed or lost; retrying: {}",
          context.getCause().getMessage());
    } else {
      context.getReconnector().reconnect(false);
    }
  }

  /**
   * Runs on every connect, the first and each reconnect. A connect that succeeds after a stop, for
   * example when the broker comes back during shutdown, is closed again instead of subscribing.
   */
  void onConnected() {
    if (running) {
      subscribe();
    } else {
      stop();
    }
  }

  /** Subscribes to the reply and heartbeat topics. */
  void subscribe() {
    try {
      client
          .toBlocking()
          .subscribeWith()
          .addSubscription()
          .topicFilter(settings.replyTopic())
          .qos(MqttQos.AT_LEAST_ONCE)
          .applySubscription()
          .addSubscription()
          .topicFilter(settings.heartbeatTopic())
          .qos(MqttQos.AT_MOST_ONCE)
          .applySubscription()
          .send();
      subscribed = true;
    } catch (Mqtt3SubAckException | MqttClientStateException e) {
      subscribed = false;
      log.warn("Subscribing to printer replies failed: {}", e.getMessage());
    }
  }

  /**
   * Hands a printer message to whoever waits for its ticket id and, for a claimed printer, to the
   * listener. Traffic past the bounds is dropped and counted (KAN-272).
   */
  void onMessage(Mqtt3Publish publish) {
    if (!gate.admit()) {
      drop("printers sent more than the platform-wide budget");
      return;
    }
    if (publish.getPayload().map(bytes -> bytes.remaining() > MAX_PAYLOAD_BYTES).orElse(false)) {
      drop("a message was larger than any printer message");
      return;
    }
    String payload =
        publish
            .getPayload()
            .map(bytes -> StandardCharsets.UTF_8.decode(bytes).toString())
            .orElse("");
    PrinterMessage.parse(payload)
        .ifPresent(message -> {
          // A waiting job gets its replies even from an unclaimed printer: a claim code is
          // printed before the printer is claimed.
          BlockingQueue<PrinterMessage> queue = waiting.get(message.ticketId());
          if (queue != null && !queue.offer(message)) {
            drop("a print job got more replies than any printer sends");
          }
          String cpuId = Printer.cpuIdOf(message.printerId());
          boolean claimed;
          try {
            claimed = gate.isClaimed(cpuId);
          } catch (RuntimeException e) {
            // The lookup runs on the client's thread; a failing database must not escape it.
            drop("checking whether a printer is claimed failed");
            return;
          }
          // A printer not claimed yet heartbeats while it is being set up: ignored, not counted.
          if (!claimed) {
            return;
          }
          boolean signOff = message.type() == PrinterMessage.Type.OFFLINE;
          if (gate.record(cpuId, signOff)) {
            messages.execute(() -> notifyListener(message));
          } else {
            drop("a printer sent more status updates than any printer needs");
          }
        });
  }

  /** Counts a dropped message and warns about drops at most once a minute. */
  private void drop(String reason) {
    long total = dropped.incrementAndGet();
    if (dropWarnings.tryConsume(1)) {
      log.warn("Dropping printer traffic: {} ({} dropped since start)", reason, total);
    }
  }

  /** Runs the listener; a failure is logged, never thrown into the client. */
  private void notifyListener(PrinterMessage message) {
    try {
      listener.accept(message);
    } catch (RuntimeException e) {
      log.warn("Recording a message from printer {} failed", message.printerId(), e);
    }
  }

  /** The replies to one ticket id, in the order they arrive. */
  public final class Replies implements AutoCloseable {

    private final String ticketId;
    private final BlockingQueue<PrinterMessage> queue;

    /** Wraps the queue registered for a ticket id. */
    private Replies(String ticketId, BlockingQueue<PrinterMessage> queue) {
      this.ticketId = ticketId;
      this.queue = queue;
    }

    /** The next reply, or empty when none arrives within the timeout. */
    public Optional<PrinterMessage> next(Duration timeout) {
      try {
        return Optional.ofNullable(queue.poll(timeout.toMillis(), TimeUnit.MILLISECONDS));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return Optional.empty();
      }
    }

    /** Stops collecting replies for this ticket id. */
    @Override
    public void close() {
      waiting.remove(ticketId, queue);
    }
  }
}
