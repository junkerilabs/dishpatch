package dev.manish.dishpatch.identity.application;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Duration;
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
 * <p>Windows live in a bounded Caffeine cache that drops each one when it ends, so memory stays
 * bounded however many keys arrive. State is per instance: with several instances the bound
 * multiplies by the instance count, which still keeps volume bounded.
 */
final class AuditFloodGuard {

  private static final Logger LOG = LoggerFactory.getLogger(AuditFloodGuard.class);
  private static final int MAX_ENTRIES_PER_WINDOW = 20;
  private static final Duration WINDOW = Duration.ofMinutes(1);
  static final long MAX_KEYS = 10_000;

  private final Cache<String, Window> windows;

  /** Creates the guard on the system clock. */
  AuditFloodGuard() {
    this(Ticker.systemTicker());
  }

  /**
   * Creates the guard.
   *
   * @param ticker the time source windows end by, a fake one in tests
   */
  AuditFloodGuard(Ticker ticker) {
    this.windows =
        Caffeine.newBuilder().maximumSize(MAX_KEYS).expireAfterWrite(WINDOW).ticker(ticker).build();
  }

  /**
   * Whether one more entry for this key may be recorded now.
   *
   * @param key the actor or target and action, such as {@code ACCESS_DENIED:<userId>}
   * @return true while the window's cap has not been reached
   */
  boolean allow(String key) {
    Window window = windows.get(key, ignored -> new Window());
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

  /** How many windows are held, after dropping ended ones; for tests of the bound. */
  long heldWindows() {
    windows.cleanUp();
    return windows.estimatedSize();
  }

  private static final class Window {

    private final AtomicInteger count = new AtomicInteger();
    private final AtomicBoolean warned = new AtomicBoolean();
  }
}
