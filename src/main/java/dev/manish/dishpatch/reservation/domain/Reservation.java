package dev.manish.dishpatch.reservation.domain;

import dev.manish.dishpatch.reservation.ReservationStatus;
import dev.manish.dishpatch.reservation.ReservationView.Guest;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A party's booking at a location (KAN-303). It holds its seats from its start to its end, which is
 * fixed when it is booked, so a later change to the location's usual stay moves no existing
 * booking.
 */
@Entity
@Table(name = "reservations")
public class Reservation extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(updatable = false)
  private UUID customerId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private ReservationStatus status = ReservationStatus.BOOKED;

  @Column(nullable = false)
  private int partySize;

  @Column(nullable = false)
  private Instant startsAt;

  @Column(nullable = false)
  private Instant endsAt;

  @Column(nullable = false)
  private String guestName;

  @Column(nullable = false)
  private String guestEmail;

  @Column(nullable = false)
  private String guestPhone;

  @Column(nullable = false)
  private String note;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected Reservation() {}

  /**
   * A new booking.
   *
   * @param locationId the location
   * @param customerId the signed-in customer who booked, or empty for a guest
   * @param stay when the party comes and how many
   * @param guest who booked
   */
  public Reservation(UUID locationId, Optional<UUID> customerId, Stay stay, Guest guest) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.customerId = customerId.orElse(null);
    this.partySize = stay.guests();
    this.startsAt = stay.from();
    this.endsAt = stay.to();
    this.guestName = guest.name().strip();
    this.guestEmail = guest.email().strip().toLowerCase(Locale.ROOT);
    this.guestPhone = guest.phone();
    this.note = guest.note().strip();
  }

  /** Calls the booking off, which frees its seats. */
  public void cancel() {
    this.status = ReservationStatus.CANCELLED;
  }

  /**
   * The location.
   *
   * @return its id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * Where the booking stands.
   *
   * @return the status
   */
  public ReservationStatus getStatus() {
    return status;
  }

  /**
   * When the party comes and how many.
   *
   * @return the stay
   */
  public Stay getStay() {
    return new Stay(startsAt, endsAt, partySize);
  }

  /**
   * Who booked.
   *
   * @return the contact details and note
   */
  public Guest getGuest() {
    return new Guest(guestName, guestEmail, guestPhone, note);
  }
}
