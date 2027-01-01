package dev.manish.dishpatch.order.domain;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * A call to a location's phone line.
 *
 * @param id the call
 * @param phone the caller's number in E.164 form, or empty when they hide it
 * @param name who the caller is: as staff saved them, else as on their latest order, else as the
 *     phone company says
 * @param nameSource where the name is from; present with a name
 * @param line the line that rang, for a location with more than one
 * @param startedAt when it started to ring
 * @param answeredAt when somebody picked up, when what hears the line can tell
 * @param endedAt when it ended, likewise
 * @param settledAt since when nobody has to call back, for a missed call
 * @param order the order taken from it
 * @param callerOrders how many orders the location has with the number, cancelled ones left out
 */
public record PhoneCall(
    UUID id,
    Optional<String> phone,
    Optional<String> name,
    Optional<NameSource> nameSource,
    Optional<String> line,
    Instant startedAt,
    Optional<Instant> answeredAt,
    Optional<Instant> endedAt,
    Optional<Instant> settledAt,
    Optional<TakenOrder> order,
    int callerOrders) {

  /** A phone rings no longer than this; after it, a call that nothing more is heard of is over. */
  static final Duration LONGEST_RING = Duration.ofMinutes(2);

  /**
   * How the call went.
   *
   * @param now the time
   * @return the state
   */
  public State state(Instant now) {
    if (answeredAt.isPresent()) {
      return State.ANSWERED;
    }
    if (endedAt.isPresent()) {
      return State.MISSED;
    }
    if (order.isPresent()) {
      return State.ANSWERED;
    }
    return startedAt.isAfter(now.minus(LONGEST_RING)) ? State.RINGING : State.NOT_KNOWN;
  }

  /**
   * Whether the caller still waits for somebody to call back.
   *
   * @param now the time
   * @return true for a missed call that nobody settled
   */
  public boolean waitsForCallBack(Instant now) {
    return state(now) == State.MISSED && settledAt.isEmpty();
  }

  /** Leaves the caller out of logs. */
  @Override
  public String toString() {
    return "PhoneCall[id=%s]".formatted(id);
  }

  /** How a call went. */
  public enum State {
    /** The phone rings now. */
    RINGING,
    /** Somebody picked up, or took an order from it. */
    ANSWERED,
    /** It ended before anybody picked up. */
    MISSED,
    /** It rang, and what hears the line can't tell more. */
    NOT_KNOWN
  }

  /** Where a caller's name is from. */
  public enum NameSource {
    /** Staff saved it. */
    SAVED,
    /** It is on the latest order with the number. */
    ORDER,
    /** The phone company sent it with the call. It may be out of date or somebody else's. */
    PHONE_COMPANY
  }

  /**
   * An order taken from a call.
   *
   * @param id the order
   * @param number its number
   * @param total what it came to
   * @param currency the currency of the total
   */
  public record TakenOrder(UUID id, String number, BigDecimal total, String currency) {}
}
