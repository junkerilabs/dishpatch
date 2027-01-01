package dev.manish.dishpatch.order.domain;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * How far an order came on its way into a till that is not ours (KAN-439).
 *
 * @param orderId the order
 * @param version the order's version now
 * @param state what the program said last
 * @param otherNumber its number in that till
 * @param reason why it did not go in, or what is left to do
 * @param reportedAt when the program said so
 * @param checked whether a person looked at it and wants it sent
 */
public record OtherTillEntry(
    UUID orderId,
    long version,
    Optional<State> state,
    Optional<String> otherNumber,
    Optional<String> reason,
    Optional<Instant> reportedAt,
    boolean checked) {

  /** How far the program says that an order came. */
  public enum State {
    /** It is in that till. */
    IN,
    /** It could not be put in. */
    FAILED,
    /** The program did not put it in, because a person has to look first. */
    HELD,
    /** It is in that till, and something is left to do there by hand. */
    FOLLOW_UP
  }

  /** What a person decides about an order that waits for them. */
  public enum Answer {
    /** The program puts it in. */
    SEND,
    /** A person rang it in there, or did there what was left to do. */
    RANG_IN
  }

  /**
   * What the program says of an order.
   *
   * @param state how far it came
   * @param otherNumber its number in that till
   * @param reason why it did not go in, or what is left to do
   * @param version the order's version that this is about
   */
  public record Report(
      State state, Optional<String> otherNumber, Optional<String> reason, long version) {}

  /**
   * What was known of an order.
   *
   * @param state what the program said last
   * @param otherNumber its number in that till
   * @param answer what a person decided since
   */
  public record Known(
      Optional<State> state, Optional<String> otherNumber, Optional<Answer> answer) {}
}
