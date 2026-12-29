package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * How a location's kitchen works (KAN-369): when a ticket counts as late. Its version stands for
 * the whole setup, the stations and what each makes included, so every change goes through {@link
 * #change}.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "kitchen_setups")
public class KitchenSetup extends TenantOwnedEntity {

  /** The longest time before a ticket is late, in minutes. */
  public static final int LATE_MAX = 240;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false)
  private int lateYellowMinutes;

  @Column(nullable = false)
  private int lateRedMinutes;

  // Raises the version when only the stations changed.
  @Column(nullable = false)
  private Instant changedAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected KitchenSetup() {}

  /**
   * The setup of a location that had none.
   *
   * @param locationId the location
   */
  public KitchenSetup(UUID locationId) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
  }

  /**
   * Changes when a ticket is late, or records that the stations changed.
   *
   * @param yellowMinutes the minutes until a ticket turns yellow, from 1
   * @param redMinutes the minutes until it turns red, more than the yellow ones
   * @param now the time
   */
  public void change(int yellowMinutes, int redMinutes, Instant now) {
    if (yellowMinutes < 1 || redMinutes <= yellowMinutes || redMinutes > LATE_MAX) {
      throw new IllegalArgumentException("A ticket turns yellow, then red, within 240 minutes");
    }
    this.lateYellowMinutes = yellowMinutes;
    this.lateRedMinutes = redMinutes;
    this.changedAt = Objects.requireNonNull(now, "now");
  }

  /**
   * How long until a ticket turns yellow.
   *
   * @return the minutes
   */
  public int getLateYellowMinutes() {
    return lateYellowMinutes;
  }

  /**
   * How long until a ticket turns red.
   *
   * @return the minutes
   */
  public int getLateRedMinutes() {
    return lateRedMinutes;
  }

  /**
   * The version that {@code If-Match} checks.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }
}
