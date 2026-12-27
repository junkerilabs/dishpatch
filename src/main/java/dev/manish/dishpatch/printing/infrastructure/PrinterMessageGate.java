package dev.manish.dishpatch.printing.infrastructure;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import dev.manish.dishpatch.printing.infrastructure.PrinterSenders.Sender;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.TimeMeter;
import java.time.Duration;
import java.util.function.Predicate;

/**
 * Bounds what printer traffic may cost the application (KAN-272).
 *
 * <p>It applies three limits:
 *
 * <ul>
 *   <li>A platform-wide budget caps how many messages are handled at all; past it messages are
 *       dropped before they are parsed.
 *   <li>Only claimed printers are recorded. Whether an id is a claimed printer is cached, and
 *       looking up ids the cache does not know has its own budget, so a flood of invented ids costs
 *       a bounded number of database reads.
 *   <li>Each claimed printer's status is written at most {@link #SIGHTINGS_PER_MINUTE} times a
 *       minute, well above a printer's heartbeat every 30 seconds plus a few replies per job. A
 *       sign-off is always recorded, so a printer never shows online after leaving.
 * </ul>
 *
 * <p>On the shared reply and heartbeat topics the id in a message is whatever its sender wrote, so
 * a printer there that floods messages naming another printer can use up that printer's status
 * budget (its print jobs still get their replies). A printer that reports on its own topics, which
 * the broker lets only it write (KAN-293), is safe from that: once it has, the gate remembers it
 * and its status counts only from there.
 *
 * <p>Replies to a waiting print job are not gated here: they only reach a job whose ticket id the
 * application created, and each job takes a bounded number of them.
 */
final class PrinterMessageGate {

  /** Messages handled per second across all printers; honest traffic is far below this. */
  static final long MESSAGES_PER_SECOND = 500;

  /** Database lookups per second for printer ids the cache does not know yet. */
  static final long LOOKUPS_PER_SECOND = 20;

  /** Status writes per printer per minute. */
  static final long SIGHTINGS_PER_MINUTE = 60;

  /** How long a claimed printer is trusted without asking again. */
  static final Duration CLAIMED_TTL = Duration.ofMinutes(1);

  /** How long an unknown id stays unknown, so a newly claimed printer is seen within it. */
  static final Duration UNKNOWN_TTL = Duration.ofSeconds(5);

  private static final long MAX_TRACKED_PRINTERS = 10_000;

  private final PrinterSenders senders;
  private final Bucket messages;
  private final Bucket lookups;
  private final Cache<String, Sender> claimedIds;
  private final Cache<String, Boolean> unknownIds;
  private final Cache<String, Bucket> sightings;
  private final TimeMeter time;

  /**
   * Creates the gate with the system clock.
   *
   * @param senders whether a CPU id belongs to a claimed printer and where it reports; asked at
   *     most {@link #LOOKUPS_PER_SECOND} times a second for ids not cached
   */
  PrinterMessageGate(PrinterSenders senders) {
    this(senders, TimeMeter.SYSTEM_NANOTIME, Ticker.systemTicker());
  }

  /** Creates the gate for printers that only use the shared topics, with clocks tests control. */
  PrinterMessageGate(Predicate<String> claimed, TimeMeter time, Ticker ticker) {
    this(PrinterSenders.claimedOnly(claimed), time, ticker);
  }

  /** Creates the gate with clocks that tests control. */
  PrinterMessageGate(PrinterSenders senders, TimeMeter time, Ticker ticker) {
    this.senders = senders;
    this.time = time;
    this.messages = perSecond(MESSAGES_PER_SECOND);
    this.lookups = perSecond(LOOKUPS_PER_SECOND);
    this.claimedIds =
        Caffeine.newBuilder()
            .maximumSize(MAX_TRACKED_PRINTERS)
            .expireAfterWrite(CLAIMED_TTL)
            .ticker(ticker)
            .build();
    this.unknownIds = cache(UNKNOWN_TTL, ticker);
    this.sightings =
        Caffeine.newBuilder()
            .maximumSize(MAX_TRACKED_PRINTERS)
            .expireAfterAccess(Duration.ofMinutes(2))
            .ticker(ticker)
            .build();
  }

  /** Whether one more message fits the platform-wide budget, counting it when it does. */
  boolean admit() {
    return messages.tryConsume(1);
  }

  /**
   * Whether a message naming this printer should update its status.
   *
   * @param cpuId the printer id the message names, normalised
   * @param signOff whether the message is a sign-off, always recorded for a claimed printer
   */
  boolean record(String cpuId, boolean signOff) {
    if (!isClaimed(cpuId)) {
      return false;
    }
    return signOff
        || sightings
            .get(cpuId, id -> limit(SIGHTINGS_PER_MINUTE, Duration.ofMinutes(1)))
            .tryConsume(1);
  }

  /**
   * Whether the id is a claimed printer of any tenant: cached, and looked up at most {@link
   * #LOOKUPS_PER_SECOND} times a second, so an id the budget leaves unchecked counts as unknown.
   */
  boolean isClaimed(String cpuId) {
    return sender(cpuId) != Sender.UNKNOWN;
  }

  /**
   * Where a printer's status may come from, cached and looked up as {@link #isClaimed} says.
   *
   * @param cpuId the printer id the message names, normalised
   */
  Sender sender(String cpuId) {
    Sender known = claimedIds.getIfPresent(cpuId);
    if (known != null) {
      return known;
    }
    if (unknownIds.getIfPresent(cpuId) != null || !lookups.tryConsume(1)) {
      return Sender.UNKNOWN;
    }
    Sender found = senders.lookup(cpuId);
    if (found == Sender.UNKNOWN) {
      unknownIds.put(cpuId, Boolean.TRUE);
    } else {
      claimedIds.put(cpuId, found);
    }
    return found;
  }

  /**
   * Remembers that a claimed printer reported on its own topics, so its status counts only from
   * there from now on.
   *
   * @param cpuId the printer id, normalised
   */
  void movedToOwnTopics(String cpuId) {
    claimedIds.put(cpuId, Sender.OWN_TOPICS);
  }

  /**
   * Forgets what is known about a printer, so the next message asks again: after recording its move
   * failed, its next message on its own topics tries again.
   *
   * @param cpuId the printer id, normalised
   */
  void forget(String cpuId) {
    claimedIds.invalidate(cpuId);
  }

  private static Cache<String, Boolean> cache(Duration ttl, Ticker ticker) {
    return Caffeine.newBuilder()
        .maximumSize(MAX_TRACKED_PRINTERS)
        .expireAfterWrite(ttl)
        .ticker(ticker)
        .build();
  }

  private Bucket perSecond(long tokens) {
    return limit(tokens, Duration.ofSeconds(1));
  }

  private Bucket limit(long tokens, Duration period) {
    return Bucket.builder()
        .addLimit(Bandwidth.builder().capacity(tokens).refillGreedy(tokens, period).build())
        .withCustomTimePrecision(time)
        .build();
  }
}
