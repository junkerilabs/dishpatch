package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.application.CallChange;
import dev.manish.dishpatch.order.application.LiveChange;
import dev.manish.dishpatch.order.application.LiveOrderProperties;
import dev.manish.dishpatch.order.application.OrderChange;
import dev.manish.dishpatch.order.application.OrderStream;
import dev.manish.dishpatch.order.application.OrderStream.Opened;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedRuntimeException;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Writes a live order stream to its client as server-sent events (KAN-107), on a virtual thread of
 * its own that ends with the stream.
 */
@Component
class OrderStreamWriter {

  /** A change to an order; the data is {@link OrderChangeResponse}. */
  static final String CHANGED = "order-changed";

  /**
   * A call to the location's phone line changed. It is not told again to a client that missed it.
   */
  static final String CALL = "call-changed";

  /** The stream is open and the client knows everything up to now. */
  static final String READY = "ready";

  /** More may have changed than the client was told, so it reads its orders again. */
  static final String RELOAD = "reload";

  /** Nothing changed lately; shows the connection still works. */
  static final String HEARTBEAT = "heartbeat";

  private static final Logger LOG = LoggerFactory.getLogger(OrderStreamWriter.class);

  private final LiveOrderProperties settings;
  private final Clock clock;

  /**
   * Creates the writer.
   *
   * @param settings the heartbeat and the longest a stream lasts
   * @param clock the current time
   */
  OrderStreamWriter(LiveOrderProperties settings, Clock clock) {
    this.settings = settings;
    this.clock = clock;
  }

  /**
   * Starts writing the stream.
   *
   * @param opened the stream and what the client missed
   * @param accessEnds when the caller's access token expires, or empty for a guest's link
   * @param stillAllowed asked before each event after the first ones; the stream ends once it says
   *     no
   * @return the response body
   */
  SseEmitter write(Opened opened, Optional<Instant> accessEnds, BooleanSupplier stillAllowed) {
    Instant longest = clock.instant().plus(settings.maxDuration());
    Instant end = accessEnds.filter(longest::isAfter).orElse(longest);
    // The writer ends the stream itself, so the servlet container needs no timeout.
    SseEmitter emitter = new UnbufferedEmitter();
    OrderStream stream = opened.stream();
    emitter.onCompletion(stream::close);
    emitter.onError(failure -> stream.close());
    Thread.ofVirtual().name("order-stream").start(() -> write(opened, end, stillAllowed, emitter));
    return emitter;
  }

  private void write(Opened opened, Instant end, BooleanSupplier stillAllowed, SseEmitter emitter) {
    try (OrderStream stream = opened.stream()) {
      for (OrderChange missed : opened.missed()) {
        send(emitter, missed);
      }
      send(emitter, opened.complete() ? READY : RELOAD);
      Duration left = Duration.between(clock.instant(), end);
      while (left.isPositive() && !stream.isClosed()) {
        boolean lastWait = left.compareTo(settings.heartbeat()) <= 0;
        Optional<LiveChange> change = stream.next(lastWait ? left : settings.heartbeat());
        if (!stillAllowed.getAsBoolean()) {
          break;
        }
        if (change.isPresent()) {
          send(emitter, change.get());
        } else if (!lastWait && !stream.isClosed()) {
          send(emitter, HEARTBEAT);
        }
        left = Duration.between(clock.instant(), end);
      }
      emitter.complete();
    } catch (IOException | IllegalStateException gone) {
      // The client went away; the servlet container ends the request.
      LOG.debug("A live order stream ended", gone);
    } catch (NestedRuntimeException unknown) {
      // Whether the caller may go on could not be read, so they connect again and are checked anew.
      LOG.warn("A live order stream ended because its access could not be checked", unknown);
      emitter.complete();
    } catch (InterruptedException stopping) {
      Thread.currentThread().interrupt();
      emitter.complete();
    }
  }

  private static void send(SseEmitter emitter, LiveChange change) throws IOException {
    switch (change) {
      case OrderChange order -> send(emitter, CHANGED, order, OrderChangeResponse.of(order));
      case CallChange call -> send(emitter, CALL, call, CallChangeResponse.of(call));
    }
  }

  private static void send(SseEmitter emitter, String name, LiveChange change, Object data)
      throws IOException {
    emitter.send(
        SseEmitter.event()
            .name(name)
            .id(change.at().toString())
            .data(data, MediaType.APPLICATION_JSON));
  }

  /**
   * Sends an event without data of its own. Its id moves the client's position on, so a stream that
   * stayed quiet for hours still catches up from its last heartbeat. Browsers drop an event whose
   * data is empty, hence the empty object.
   */
  private void send(SseEmitter emitter, String name) throws IOException {
    emitter.send(
        SseEmitter.event()
            .name(name)
            .id(clock.instant().toString())
            .data(Map.of(), MediaType.APPLICATION_JSON));
  }

  /** Without a timeout, and asking nginx, if it is the proxy in front, not to hold events back. */
  private static final class UnbufferedEmitter extends SseEmitter {

    UnbufferedEmitter() {
      super(0L);
    }

    @Override
    protected void extendResponse(ServerHttpResponse response) {
      super.extendResponse(response);
      response.getHeaders().set("X-Accel-Buffering", "no");
    }
  }
}
