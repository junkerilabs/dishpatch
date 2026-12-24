package dev.manish.dishpatch.reservation;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/** Where a reservation stands. The names are stored, so renaming one needs a migration. */
public enum ReservationStatus {
  /** Confirmed; the party is expected. */
  BOOKED,
  /** The party is at its table. */
  SEATED,
  /** The party has left. */
  COMPLETED,
  /** The party never came. */
  NO_SHOW,
  /** Called off by the guest or the restaurant, for good. */
  CANCELLED;

  /** The statuses that hold the party's seats, so its guests count toward the guest limit. */
  public static final Set<ReservationStatus> HOLDING_SEATS =
      Arrays.stream(values())
          .filter(ReservationStatus::holdsSeats)
          .collect(Collectors.toUnmodifiableSet());

  /**
   * Whether the party's seats are taken.
   *
   * @return true while the party is expected or seated
   */
  public boolean holdsSeats() {
    return this == BOOKED || this == SEATED;
  }

  /**
   * Whether staff may move a reservation from this status to another. Each step can be taken back,
   * for a wrong tap or a party that comes late, except a cancellation, which the guest was told of.
   *
   * @param next the status asked for
   * @return true when the move is allowed
   */
  public boolean canBecome(ReservationStatus next) {
    return switch (this) {
      case BOOKED -> next == SEATED || next == NO_SHOW || next == CANCELLED;
      case SEATED -> next == BOOKED || next == COMPLETED;
      case NO_SHOW -> next == BOOKED || next == SEATED;
      case COMPLETED -> next == SEATED;
      case CANCELLED -> false;
    };
  }
}
