package dev.manish.dishpatch.reservation.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;

/**
 * One private link that opens a reservation (KAN-303). Each email about it gets its own, and the
 * earlier ones keep working. Only the token's hash is kept.
 */
@Entity
@Table(name = "reservation_links")
public class ReservationLink extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID reservationId;

  @Column(nullable = false, updatable = false)
  private String tokenHash;

  /** For Hibernate, which creates instances when it loads rows. */
  protected ReservationLink() {}

  /**
   * A new link.
   *
   * @param reservationId the reservation it opens
   * @param tokenHash the SHA-256 hash of the link's token
   */
  public ReservationLink(UUID reservationId, String tokenHash) {
    this.reservationId = Objects.requireNonNull(reservationId, "reservationId");
    this.tokenHash = Objects.requireNonNull(tokenHash, "tokenHash");
  }

  /**
   * The reservation the link opens.
   *
   * @return its id
   */
  public UUID getReservationId() {
    return reservationId;
  }
}
