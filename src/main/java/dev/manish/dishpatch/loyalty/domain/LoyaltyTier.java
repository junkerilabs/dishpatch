package dev.manish.dishpatch.loyalty.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

/**
 * A tier of the program. Archived rather than deleted, so members' history keeps pointing at it.
 * Names and thresholds are unique among the tiers that are not archived (V400).
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "loyalty_tiers")
public class LoyaltyTier extends TenantOwnedEntity {

  private static final BigDecimal MAX_MULTIPLIER = BigDecimal.TEN;

  @Column(nullable = false)
  private String name;

  @Column(nullable = false)
  private int minPoints;

  @Column(nullable = false)
  private BigDecimal earnMultiplier;

  private String benefits;

  @Column(nullable = false)
  private boolean active;

  private Instant archivedAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected LoyaltyTier() {}

  private LoyaltyTier(String name, int minPoints, BigDecimal earnMultiplier, String benefits) {
    this.name = name;
    this.minPoints = minPoints;
    this.earnMultiplier = earnMultiplier;
    this.benefits = benefits;
    this.active = true;
  }

  /**
   * Creates an active tier.
   *
   * @param name what members see, 1 to 50 characters
   * @param minPoints the qualifying points that reach it, zero or more
   * @param earnMultiplier what it multiplies an order's points by, 1 to 10
   * @param benefits what members are told they get, or {@code null}
   * @return the tier, not yet saved
   * @throws IllegalArgumentException if the threshold or multiplier is out of range
   */
  public static LoyaltyTier create(
      String name, int minPoints, BigDecimal earnMultiplier, String benefits) {
    check(minPoints, earnMultiplier);
    return new LoyaltyTier(name.strip(), minPoints, earnMultiplier, benefits);
  }

  /**
   * Replaces the tier's details. Moving the threshold is how tiers are put in a new order.
   *
   * @param name what members see, 1 to 50 characters
   * @param minPoints the qualifying points that reach it, zero or more
   * @param earnMultiplier what it multiplies an order's points by, 1 to 10
   * @param benefits what members are told they get, or {@code null}
   * @param active whether members can reach it
   * @throws IllegalArgumentException if the threshold or multiplier is out of range
   * @throws IllegalStateException if the tier is archived
   */
  public void update(
      String name, int minPoints, BigDecimal earnMultiplier, String benefits, boolean active) {
    if (isArchived()) {
      throw new IllegalStateException("An archived tier cannot be changed");
    }
    check(minPoints, earnMultiplier);
    this.name = name.strip();
    this.minPoints = minPoints;
    this.earnMultiplier = earnMultiplier;
    this.benefits = benefits;
    this.active = active;
  }

  /**
   * Archives the tier: members can no longer reach it and it leaves the uniqueness checks, but
   * their history keeps pointing at it. Archiving twice keeps the first time.
   *
   * @param now the time of the change
   */
  public void archive(Instant now) {
    if (archivedAt == null) {
      archivedAt = now;
    }
  }

  /**
   * What members see.
   *
   * @return the name
   */
  public String getName() {
    return name;
  }

  /**
   * The qualifying points that reach the tier.
   *
   * @return the threshold, zero or more
   */
  public int getMinPoints() {
    return minPoints;
  }

  /**
   * What the tier multiplies an order's points by.
   *
   * @return the multiplier, 1 to 10
   */
  public BigDecimal getEarnMultiplier() {
    return earnMultiplier;
  }

  /**
   * Whether staff have the tier switched on.
   *
   * @return true when on
   */
  public boolean isActive() {
    return active;
  }

  /**
   * Whether the tier is archived.
   *
   * @return true when archived
   */
  public boolean isArchived() {
    return archivedAt != null;
  }

  /**
   * When the tier was archived.
   *
   * @return the time, or empty when it is not archived
   */
  public Optional<Instant> getArchivedAt() {
    return Optional.ofNullable(archivedAt);
  }

  /**
   * The optimistic-lock version.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  private static void check(int minPoints, BigDecimal earnMultiplier) {
    if (minPoints < 0
        || earnMultiplier.compareTo(BigDecimal.ONE) < 0
        || earnMultiplier.compareTo(MAX_MULTIPLIER) > 0) {
      throw new IllegalArgumentException(
          "A tier needs 0 or more points and a multiplier of 1 to 10");
    }
  }

  /**
   * What members are told the tier gives them.
   *
   * @return the text, or empty when there is none
   */
  public Optional<String> getBenefits() {
    return Optional.ofNullable(benefits);
  }

  /**
   * The tier as the rules see it. An archived tier is not active.
   *
   * @return the tier
   * @throws NullPointerException if the tier is not saved yet, so has no id
   */
  public Tier toTier() {
    return new Tier(getId(), name, minPoints, earnMultiplier, active && !isArchived());
  }
}
