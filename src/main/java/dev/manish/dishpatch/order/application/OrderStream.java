package dev.manish.dishpatch.order.application;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * One open screen's changes, waiting to be written to it (KAN-107). The listener's thread adds them
 * and the screen's own thread takes them, so a slow connection holds up nobody else. A screen that
 * falls {@value #MAX_WAITING} changes behind is closed; it connects again and catches up.
 */
public final class OrderStream implements AutoCloseable {

  /** The most changes that wait for a slow connection. */
  static final int MAX_WAITING = 100;

  private final String holder;
  private final Interest interest;
  private final Consumer<OrderStream> onClose;
  // An empty entry wakes the reader when the stream closes.
  private final BlockingQueue<Optional<LiveChange>> waiting =
      new LinkedBlockingQueue<>(MAX_WAITING);
  private volatile boolean closed;

  /**
   * Opens a stream.
   *
   * @param holder who holds it, for the limit per person
   * @param interest which changes it gets
   * @param onClose told when it closes, perhaps more than once
   */
  OrderStream(String holder, Interest interest, Consumer<OrderStream> onClose) {
    this.holder = holder;
    this.interest = interest;
    this.onClose = onClose;
  }

  /**
   * Waits for the next change.
   *
   * @param timeout how long to wait
   * @return the change, or empty when none came in time or the stream closed
   * @throws InterruptedException when the thread is asked to stop
   */
  public Optional<LiveChange> next(Duration timeout) throws InterruptedException {
    return Optional.ofNullable(waiting.poll(timeout.toNanos(), TimeUnit.NANOSECONDS))
        .flatMap(Function.identity());
  }

  /**
   * Whether the stream was closed, so its connection has to end.
   *
   * @return true once closed
   */
  public boolean isClosed() {
    return closed;
  }

  @Override
  public void close() {
    closed = true;
    onClose.accept(this);
    // The reader stops at once instead of writing what still waits.
    waiting.clear();
    waiting.offer(Optional.empty());
  }

  String holder() {
    return holder;
  }

  void offer(OrderChangeMessage message) {
    if (interest.covers(message) && !closed && !waiting.offer(Optional.of(message.what()))) {
      close();
    }
  }

  /**
   * Which changes a stream gets.
   *
   * @param tenantId the restaurant
   * @param locationId the location
   * @param orderId only this order, or empty for everything at the location
   */
  record Interest(UUID tenantId, UUID locationId, Optional<UUID> orderId) {

    boolean covers(OrderChangeMessage message) {
      return message.tenantId().equals(tenantId)
          && message.what().locationId().equals(locationId)
          && orderId.map(id -> isAbout(id, message.what())).orElse(true);
    }

    /** What the kitchen does with an order is for the location's screens, not the customer's. */
    private static boolean isAbout(UUID orderId, LiveChange what) {
      return what instanceof OrderChange change
          && orderId.equals(change.orderId())
          && change.type() != OrderChange.Type.KITCHEN;
    }
  }

  /**
   * A stream with what the client has to hear first.
   *
   * @param stream the stream
   * @param missed what changed while the client was away, oldest first
   * @param complete false when more may have changed than {@code missed} says, so the client
   *     reloads
   */
  public record Opened(OrderStream stream, List<OrderChange> missed, boolean complete) {

    /** Copies the list. */
    public Opened {
      missed = List.copyOf(missed);
    }
  }
}
