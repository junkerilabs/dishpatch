package dev.manish.dishpatch.timeclock.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * What a person earns an hour from a day on, until their next rate begins (KAN-513). One never
 * changes: a correction ends it and puts another in its place, and both can be read.
 */
@Entity
@Table(name = "pay_rates")
public class PayRate extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID userId;

  @Column(nullable = false, updatable = false)
  private LocalDate startsOn;

  @Column(nullable = false, updatable = false)
  private BigDecimal hourlyRate;

  @Column(nullable = false, updatable = false)
  private UUID setBy;

  @Column(nullable = false, updatable = false)
  private Instant setAt;

  private UUID endedBy;

  private Instant endedAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected PayRate() {}

  /**
   * A rate.
   *
   * @param userId whose pay it is
   * @param startsOn the first day it counts for
   * @param hourlyRate the amount for an hour, in the currency of where they work
   * @param setBy who sets it
   * @param setAt when
   */
  public PayRate(
      UUID userId, LocalDate startsOn, BigDecimal hourlyRate, UUID setBy, Instant setAt) {
    this.userId = Objects.requireNonNull(userId, "userId");
    this.startsOn = Objects.requireNonNull(startsOn, "startsOn");
    this.hourlyRate = Objects.requireNonNull(hourlyRate, "hourlyRate");
    this.setBy = Objects.requireNonNull(setBy, "setBy");
    this.setAt = Objects.requireNonNull(setAt, "setAt");
  }

  /**
   * Makes it count no longer, for no day.
   *
   * @param by who takes it back or puts another in its place
   * @param at when
   */
  public void end(UUID by, Instant at) {
    if (endedAt == null) {
      endedBy = Objects.requireNonNull(by, "by");
      endedAt = Objects.requireNonNull(at, "at");
    }
  }

  /**
   * Whose pay it is.
   *
   * @return the user id
   */
  public UUID getUserId() {
    return userId;
  }

  /**
   * The first day it counts for.
   *
   * @return the day
   */
  public LocalDate getStartsOn() {
    return startsOn;
  }

  /**
   * The amount for an hour.
   *
   * @return the amount, above zero
   */
  public BigDecimal getHourlyRate() {
    return hourlyRate;
  }

  /**
   * Who set it.
   *
   * @return the user id
   */
  public UUID getSetBy() {
    return setBy;
  }

  /**
   * When it was set.
   *
   * @return the time
   */
  public Instant getSetAt() {
    return setAt;
  }

  /**
   * Who took it back or put another in its place.
   *
   * @return the user id, or empty while it counts
   */
  public Optional<UUID> getEndedBy() {
    return Optional.ofNullable(endedBy);
  }

  /**
   * When it stopped counting.
   *
   * @return the time, or empty while it counts
   */
  public Optional<Instant> getEndedAt() {
    return Optional.ofNullable(endedAt);
  }

  /**
   * The optimistic lock version.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }
}
