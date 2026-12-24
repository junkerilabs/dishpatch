package dev.manish.dishpatch.reservation;

/** Where a reservation stands. The names are stored, so renaming one needs a migration. */
public enum ReservationStatus {
  /** Confirmed; the party is expected. */
  BOOKED,
  /** Called off; its seats are free again. */
  CANCELLED
}
