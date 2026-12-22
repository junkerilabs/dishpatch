package dev.manish.dishpatch.identity.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bounds audit-log volume under flooding (KAN-252): repeated entries of one kind for one actor or
 * target are recorded up to a cap per window, then dropped with one warning, so a denial or
 * locked-account flood cannot fill the append-only log. The first entries, which show the attack,
 * are always kept.
 *
 * <p>State is per instance: with several instances the bound multiplies by the instance count,
 * which still keeps volume bounded, and the shared global rate limit caps the request rate behind
 * it.
 */
final class AuditFloodGuard {

  private static final Logger LOG = LoggerFactory.getLogger(AuditFloodGuard.class);
  private static final int MAX_ENTRIES_PER_WINDOW = 20;
  private static final Duration WINDOW = Duration.ofMinutes(1);
  private static final int MAX_KEYS = 10_000;

  private final Clock clock;
  private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

  AuditFloodGuard(Clock clock) {
    this.clock = clock;
  }

  /**
   * Whether one more entry for this key may be recorded now.
   *
   * @param key the actor or target and action, such as {@code ACCESS_DENIED:<userId>}
   * @return true while the window's cap has not been reached
   */
  boolean allow(String key) {
    Instant now = clock.instant();
    if (windows.size() > MAX_KEYS) {
      windows.entrySet().removeIf(entry -> !now.isBefore(entry.getValue().endsAt));
    }
    Window window =
        windows.compute(
            key,
            (ignored, current) ->
                current == null || !now.isBefore(current.endsAt)
                    ? new Window(now.plus(WINDOW))
                    : current);
    if (window.count.incrementAndGet() <= MAX_ENTRIES_PER_WINDOW) {
      return true;
    }
    if (window.warned.compareAndSet(false, true)) {
      LOG.atWarn()
          .setMessage("Audit entries dropped: flood cap reached for this actor and action")
          .addKeyValue("auditKey", key)
          .log();
    }
    return false;
  }

  private static final class Window {

    private final Instant endsAt;
    private final AtomicInteger count = new AtomicInteger();
    private final AtomicBoolean warned = new AtomicBoolean();

    private Window(Instant endsAt) {
      this.endsAt = endsAt;
    }
  }
}
