package dev.manish.dishpatch.printing.domain;

/** How a print job ended, as far as the printer's acknowledgements show. */
public enum PrintOutcome {
  /** The printer printed the job. */
  PRINTED,
  /** The printer received the job but did not confirm printing it in time, for example no paper. */
  RECEIVED_NOT_PRINTED,
  /** The printer dropped the job because its deadline passed. */
  TIMED_OUT,
  /** The printer dropped the job because it had seen the ticket id before. */
  DISCARDED,
  /**
   * No printer confirmed receiving the job after every attempt; the printer is likely offline. A
   * job with this outcome and no printer had none to go to: none of the location's printers prints
   * that kind of document (KAN-290).
   */
  NOT_RECEIVED,
  /**
   * Not sent: the task waited too long to be worth printing (KAN-286). Staff reprint it if they
   * still need it.
   */
  EXPIRED
}
