package dev.manish.dishpatch.reservation.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A stretch of time a location takes no reservations for, such as a holiday or a private event
 * (KAN-299). Staff remove one and add another rather than change it.
 */
@Entity
@Table(name = "reservation_blocks")
public class ReservationBlock extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private Instant startsAt;

  @Column(nullable = false, updatable = false)
  private Instant endsAt;

  @Column(updatable = false)
  private String reason;

  /** For Hibernate, which creates instances when it loads rows. */
  protected ReservationBlock() {}

  /**
   * A new block.
   *
   * @param locationId the location
   * @param startsAt the first moment blocked
   * @param endsAt the first moment bookable again, after the start
   * @param reason why, for staff, or empty
   */
  public ReservationBlock(
      UUID locationId, Instant startsAt, Instant endsAt, Optional<String> reason) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.startsAt = Objects.requireNonNull(startsAt, "startsAt");
    this.endsAt = Objects.requireNonNull(endsAt, "endsAt");
    if (!endsAt.isAfter(startsAt)) {
      throw new IllegalArgumentException("a block must end after it starts");
    }
    this.reason = reason.orElse(null);
  }

  /**
   * Whether the block covers any part of a party's stay.
   *
   * @param stay the stay
   * @return true when the party would be there during the block
   */
  public boolean touches(Stay stay) {
    return startsAt.isBefore(stay.to()) && endsAt.isAfter(stay.from());
  }

  /**
   * The first moment blocked.
   *
   * @return the moment
   */
  public Instant getStartsAt() {
    return startsAt;
  }

  /**
   * The first moment bookable again.
   *
   * @return the moment
   */
  public Instant getEndsAt() {
    return endsAt;
  }

  /**
   * Why the time is blocked, for staff.
   *
   * @return the reason, or empty when none was given
   */
  public Optional<String> getReason() {
    return Optional.ofNullable(reason);
  }
}
