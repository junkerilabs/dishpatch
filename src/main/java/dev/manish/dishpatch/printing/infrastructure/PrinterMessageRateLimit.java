package dev.manish.dishpatch.printing.infrastructure;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A fixed-window cap on the messages one printer may send (KAN-272). A printer heartbeats about
 * every 30 seconds and answers each job a few times, so the cap is far above honest traffic; a
 * printer flooding its reply and heartbeat topics is dropped here before its messages can fill the
 * application's queue or the database, and other printers keep working. The window map is itself
 * capped, so invented printer ids cannot grow it without bound.
 */
final class PrinterMessageRateLimit {

  /** Messages one printer may send per window. */
  static final int MAX_MESSAGES_PER_WINDOW = 120;

  /** The window the cap counts over. */
  static final Duration WINDOW = Duration.ofMinutes(1);

  /** The most printers tracked at once; new ids past this are refused until windows expire. */
  static final int MAX_TRACKED_PRINTERS = 1_000;

  private final Clock clock;
  private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

  /** One printer's current window. */
  private record Window(Instant startedAt, int messages) {}

  /** Creates the limit with the system clock. */
  PrinterMessageRateLimit() {
    this(Clock.systemUTC());
  }

  /** Creates the limit with a clock tests control. */
  PrinterMessageRateLimit(Clock clock) {
    this.clock = clock;
  }

  /**
   * Whether a message from this printer may be processed, counting it when it may.
   *
   * @param printerId the authenticated sender, from the topic the broker let it write (KAN-272),
   *     never the id the payload claims
   * @return false when the printer is over its cap for this window
   */
  boolean allow(String printerId) {
    Instant now = clock.instant();
    if (!windows.containsKey(printerId) && windows.size() >= MAX_TRACKED_PRINTERS) {
      windows.entrySet().removeIf(entry -> expired(entry.getValue(), now));
      if (windows.size() >= MAX_TRACKED_PRINTERS) {
        return false;
      }
    }
    Window updated =
        windows.compute(
            printerId,
            (id, current) ->
                current == null || expired(current, now)
                    ? new Window(now, 1)
                    : new Window(current.startedAt(), current.messages() + 1));
    return updated.messages() <= MAX_MESSAGES_PER_WINDOW;
  }

  private static boolean expired(Window window, Instant now) {
    return !window.startedAt().plus(WINDOW).isAfter(now);
  }
}
