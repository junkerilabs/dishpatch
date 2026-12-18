package dev.manish.dishpatch.shared.logging;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.MDC;

/**
 * The correlation id that ties together the logs of one request and the work it causes.
 *
 * <p>A request gets its id from {@code X-Request-Id} or a generated one. Code that records work for
 * later, such as an outbox event, reads {@link #current()} and stores it; the worker that picks the
 * work up runs it inside {@link #callWith} so its log lines carry the same id.
 */
public final class CorrelationId {

  /**
   * What an incoming id may look like: 1 to 64 letters, digits, dots, dashes and underscores. The
   * limit keeps log lines and headers small and rules out characters that could forge log content.
   */
  private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

  /** Static helpers only. */
  private CorrelationId() {}

  /**
   * Whether a caller-supplied id can be used as is.
   *
   * @param candidate the id from a header or a stored record, possibly null
   * @return true if it is present and has the allowed form
   */
  public static boolean isValid(String candidate) {
    return candidate != null && VALID.matcher(candidate).matches();
  }

  /**
   * Creates a new id.
   *
   * @return a random UUID string
   */
  public static String generate() {
    return UUID.randomUUID().toString();
  }

  /**
   * The id of the request or job running on this thread.
   *
   * @return the id, or empty outside a request or correlated job
   */
  public static Optional<String> current() {
    return Optional.ofNullable(MDC.get(LogFields.REQUEST_ID));
  }

  /**
   * Runs work under a correlation id and restores the previous one afterwards.
   *
   * <p>An invalid or missing id is replaced with a new one, so every job's logs are correlated.
   *
   * @param id the stored id, such as an outbox event's correlation id; may be null
   * @param work the work to run
   * @param <T> the result type
   * @return the work's result
   * @throws Exception whatever the work throws
   */
  public static <T> T callWith(String id, Callable<T> work) throws Exception {
    String previous = MDC.get(LogFields.REQUEST_ID);
    MDC.put(LogFields.REQUEST_ID, isValid(id) ? id : generate());
    try {
      return work.call();
    } finally {
      restore(previous);
    }
  }

  /**
   * Runs work that throws no checked exception under a correlation id.
   *
   * @param id the stored id; may be null
   * @param work the work to run
   * @param <T> the result type
   * @return the work's result
   */
  public static <T> T supplyWith(String id, Supplier<T> work) {
    String previous = MDC.get(LogFields.REQUEST_ID);
    MDC.put(LogFields.REQUEST_ID, isValid(id) ? id : generate());
    try {
      return work.get();
    } finally {
      restore(previous);
    }
  }

  /**
   * Puts back the id that was current before, so nested work leaves the caller's id in place.
   *
   * @param previous the earlier id, or null when there was none
   */
  private static void restore(String previous) {
    if (previous == null) {
      MDC.remove(LogFields.REQUEST_ID);
    } else {
      MDC.put(LogFields.REQUEST_ID, previous);
    }
  }
}
