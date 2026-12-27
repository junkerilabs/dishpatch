package dev.manish.dishpatch.printing.infrastructure;

import java.util.function.Predicate;

/**
 * Which printers a broker connection takes status from, and where they report (KAN-293).
 *
 * <p>A printer may report on the shared reply and heartbeat topics, where the broker lets every
 * printer write, or on its own, where it lets only that printer write. Once a printer has reported
 * on its own topics, its status counts only from there, so no printer on the shared topics can
 * report in its name.
 */
public interface PrinterSenders {

  /** Where a printer's status may come from. */
  enum Sender {
    /** Not a claimed printer that uses this broker: its status is not recorded. */
    UNKNOWN,
    /** A claimed printer not yet heard on its own topics: either kind of topic counts. */
    SHARED_TOPICS,
    /** A claimed printer heard on its own topics: only those count. */
    OWN_TOPICS
  }

  /**
   * Where a printer's status may come from.
   *
   * @param cpuId the printer's CPU id, normalised
   * @return the answer, cached by the caller
   */
  Sender lookup(String cpuId);

  /**
   * Records that a claimed printer has reported on its own topics, so from now on only those count.
   *
   * @param cpuId the printer's CPU id, normalised
   */
  void reportsOnOwnTopics(String cpuId);

  /**
   * Senders that know only whether a printer is claimed and never record a move; for tests and for
   * connections that take no status.
   *
   * @param claimed whether a CPU id belongs to a claimed printer
   * @return the senders
   */
  static PrinterSenders claimedOnly(Predicate<String> claimed) {
    return new PrinterSenders() {
      @Override
      public Sender lookup(String cpuId) {
        return claimed.test(cpuId) ? Sender.SHARED_TOPICS : Sender.UNKNOWN;
      }

      @Override
      public void reportsOnOwnTopics(String cpuId) {
        // Nothing is kept.
      }
    };
  }
}
