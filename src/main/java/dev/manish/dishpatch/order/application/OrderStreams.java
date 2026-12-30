package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.application.OrderStream.Interest;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.LiveUpdatesListener;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

/**
 * The live order streams this instance holds (KAN-107). Every change to an order reaches every
 * instance; each passes it to its own streams that cover the order.
 *
 * <p>When changes may have been missed, because the database connection broke, every stream is
 * closed. Clients connect again by themselves and are told what changed meanwhile.
 */
@Component
class OrderStreams implements SmartLifecycle, LiveUpdatesListener.Receiver {

  private static final Logger LOG = LoggerFactory.getLogger(OrderStreams.class);

  /** How long opening a stream waits for the database connection behind it. */
  private static final Duration LISTEN_TIMEOUT = Duration.ofSeconds(3);

  private final LiveUpdatesListener listener;
  private final LiveOrderProperties limits;
  private final ObjectReader messages;
  private final ReentrantLock lock = new ReentrantLock();
  private final Set<OrderStream> open = new HashSet<>();
  private volatile boolean running;

  /**
   * Creates the registry.
   *
   * @param listener receives the changes from every instance
   * @param limits how many streams may be open
   * @param json reads the changes
   * @param meters counts the open streams
   */
  OrderStreams(
      LiveUpdatesListener listener,
      LiveOrderProperties limits,
      JsonMapper json,
      MeterRegistry meters) {
    this.listener = listener;
    this.limits = limits;
    // During a deployment the newer version may already send fields this one does not know.
    this.messages =
        json.readerFor(OrderChangeMessage.class)
            .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    Gauge.builder("dishpatch.orders.live.streams", this, streams -> streams.streams().size())
        .description("Open live order streams on this instance")
        .register(meters);
  }

  /**
   * Opens a stream that gets every change from now on. Close it when its connection ends.
   *
   * @param holder who holds it
   * @param limit the most streams the holder may have open
   * @param interest which changes it gets
   * @return the stream
   * @throws DomainException with {@link OrderErrorCode#TOO_MANY_LIVE_STREAMS} or {@link
   *     OrderErrorCode#LIVE_UPDATES_UNAVAILABLE}
   */
  OrderStream open(String holder, int limit, Interest interest) {
    if (!running || !listener.listen(this, LISTEN_TIMEOUT)) {
      throw unavailable();
    }
    OrderStream stream = new OrderStream(holder, interest, this::forget);
    lock.lock();
    try {
      if (!running || open.size() >= limits.maxStreams()) {
        throw unavailable();
      }
      long held = open.stream().filter(other -> other.holder().equals(holder)).count();
      if (held >= limit) {
        throw new DomainException(
            OrderErrorCode.TOO_MANY_LIVE_STREAMS,
            "Close another screen that shows live orders, or wait a moment");
      }
      open.add(stream);
    } finally {
      lock.unlock();
    }
    // A connection that broke just before the stream was added did not close it.
    if (!listener.listen(this, Duration.ZERO)) {
      stream.close();
      throw unavailable();
    }
    return stream;
  }

  @Override
  public void received(String message) {
    OrderChangeMessage change;
    try {
      change = messages.readValue(message);
    } catch (JacksonException unreadable) {
      LOG.warn("Skipped a live update this version cannot read", unreadable);
      return;
    }
    streams().forEach(stream -> stream.offer(change));
  }

  @Override
  public void interrupted() {
    streams().forEach(OrderStream::close);
  }

  @Override
  public void start() {
    running = true;
  }

  /**
   * Closes every stream. The default phase stops before the web server starts waiting for open
   * requests, which would otherwise wait for streams until its timeout.
   */
  @Override
  public void stop() {
    running = false;
    streams().forEach(OrderStream::close);
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  private List<OrderStream> streams() {
    lock.lock();
    try {
      return List.copyOf(open);
    } finally {
      lock.unlock();
    }
  }

  private void forget(OrderStream stream) {
    lock.lock();
    try {
      open.remove(stream);
    } finally {
      lock.unlock();
    }
  }

  private static DomainException unavailable() {
    return new DomainException(
        OrderErrorCode.LIVE_UPDATES_UNAVAILABLE, "Live updates are busy. Try again in a moment.");
  }
}
