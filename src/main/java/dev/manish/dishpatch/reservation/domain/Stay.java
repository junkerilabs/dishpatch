package dev.manish.dishpatch.reservation.domain;

import java.time.Instant;
import java.util.Collection;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * A party's time at the restaurant, which is what counts toward the guest limit.
 *
 * @param from when the party is seated
 * @param to when its seats are free again
 * @param guests how many are in it
 */
public record Stay(Instant from, Instant to, int guests) {

  /** Checks the parts. */
  public Stay {
    Objects.requireNonNull(from, "from");
    Objects.requireNonNull(to, "to");
    if (!to.isAfter(from) || guests < 1) {
      throw new IllegalArgumentException("a stay needs a length and at least one guest");
    }
  }

  /**
   * Whether the party is at the restaurant at a moment. It has left at the end of its stay, so a
   * party may be seated the moment another leaves.
   *
   * @param at the moment
   * @return true from the start up to, not including, the end
   */
  public boolean covers(Instant at) {
    return !at.isBefore(from) && at.isBefore(to);
  }

  /**
   * The most guests present at once while this party is here, itself included. Parties that overlap
   * this one but not each other are never counted together. The number present only rises when a
   * party arrives, so the busiest moment is this party's arrival or a later one's.
   *
   * @param others the other parties
   * @return the busiest moment's guests
   */
  public int peakWith(Collection<Stay> others) {
    return guests
        + Stream.concat(Stream.of(from), others.stream().map(Stay::from).filter(this::covers))
            .mapToInt(moment ->
                others.stream().filter(other -> other.covers(moment)).mapToInt(Stay::guests).sum())
            .max()
            .orElse(0);
  }
}
