package dev.manish.dishpatch.reservation.infrastructure;

import dev.manish.dishpatch.reservation.ReservationStatus;
import dev.manish.dishpatch.reservation.domain.Reservation;
import dev.manish.dishpatch.reservation.domain.Stay;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Saves and finds reservations, in the bound tenant. */
public interface ReservationRepository extends Repository<Reservation, UUID> {

  /**
   * Saves a reservation.
   *
   * @param reservation the reservation
   * @return the saved row
   */
  Reservation save(Reservation reservation);

  /**
   * Finds a reservation.
   *
   * @param id the reservation
   * @return the reservation, or empty when the tenant has none with that id
   */
  Optional<Reservation> findById(UUID id);

  /**
   * Finds a reservation and locks the row until the transaction ends, so a guest who taps Cancel
   * twice is answered the same way both times.
   *
   * @param id the reservation
   * @return the reservation, or empty when the tenant has none with that id
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<Reservation> findLockedById(UUID id);

  /**
   * The parties at a location for any part of a stretch of time.
   *
   * @param locationId the location
   * @param status the status whose reservations hold their seats
   * @param from the start of the stretch
   * @param to its end
   * @return each party's stay
   */
  @BoundedResult("one location's service day at most, and its guest limit caps each moment")
  @Query(
      """
      select new dev.manish.dishpatch.reservation.domain.Stay(r.startsAt, r.endsAt, r.partySize)
      from Reservation r
      where r.locationId = :locationId and r.status = :status
          and r.startsAt < :to and r.endsAt > :from
      """)
  List<Stay> findStays(UUID locationId, ReservationStatus status, Instant from, Instant to);
}
