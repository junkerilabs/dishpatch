package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.platform.PlatformFeeErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A fee setting that takes effect at a time (KAN-216). Orders priced while it is in effect may
 * depend on it, so once its time has come it never changes: a newer row replaces it. Until then an
 * operator may still correct it.
 */
@MappedSuperclass
public abstract class EffectiveDatedRow extends AuditedEntity {

  @Column(nullable = false)
  private Instant effectiveFrom;

  @Column(updatable = false)
  private UUID createdBy;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected EffectiveDatedRow() {}

  /**
   * A new row.
   *
   * @param effectiveFrom when it takes effect, not before now
   * @param createdBy the operator who added it, or {@code null} for a migration
   * @param now the current time
   * @throws DomainException if it would take effect in the past
   */
  protected EffectiveDatedRow(Instant effectiveFrom, UUID createdBy, Instant now) {
    this.effectiveFrom = notPast(effectiveFrom, now);
    this.createdBy = createdBy;
  }

  /**
   * Checks the row has not taken effect yet and moves its start.
   *
   * @param effectiveFrom the new start, not before now
   * @param now the current time
   * @throws DomainException if the row is already in effect or the new start is in the past
   */
  protected void reschedule(Instant effectiveFrom, Instant now) {
    if (isInEffect(now)) {
      throw new DomainException(
          PlatformFeeErrorCode.FEE_ROW_IN_EFFECT,
          "It took effect at %s. Add a new row with a later date instead."
              .formatted(this.effectiveFrom));
    }
    this.effectiveFrom = notPast(effectiveFrom, now);
  }

  /**
   * Whether the row has taken effect.
   *
   * @param now the current time
   * @return true once its start has come
   */
  public boolean isInEffect(Instant now) {
    return !effectiveFrom.isAfter(now);
  }

  /**
   * When the row takes effect.
   *
   * @return the start
   */
  public Instant getEffectiveFrom() {
    return effectiveFrom;
  }

  /**
   * Who added the row.
   *
   * @return the operator, or empty for a row a migration added
   */
  public Optional<UUID> getCreatedBy() {
    return Optional.ofNullable(createdBy);
  }

  /**
   * The optimistic lock version, raised by every change.
   *
   * @return the version the row had when it was loaded or last saved
   */
  public long getVersion() {
    return version;
  }

  /**
   * Refuses a start that has passed, so a row already in effect is never set again.
   *
   * @param effectiveFrom when the row would start
   * @param now the current time
   * @return the start
   * @throws DomainException with {@link PlatformFeeErrorCode#FEE_EFFECTIVE_DATE_PAST} for a start
   *     before now
   */
  public static Instant notPast(Instant effectiveFrom, Instant now) {
    Objects.requireNonNull(effectiveFrom, "effectiveFrom");
    if (effectiveFrom.isBefore(now)) {
      throw new DomainException(
          PlatformFeeErrorCode.FEE_EFFECTIVE_DATE_PAST,
          "It would start at %s, which has passed.".formatted(effectiveFrom));
    }
    return effectiveFrom;
  }
}
