package dev.manish.dishpatch.loyalty.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A tier as the rules see it, and how a member's tier is worked out. Pure.
 *
 * @param id the tier's id
 * @param name what members see
 * @param minPoints the qualifying points that reach the tier, zero or more
 * @param earnMultiplier what the tier multiplies an order's points by, 1 or more
 * @param active whether the tier can be reached; an archived tier is not active
 */
public record Tier(UUID id, String name, int minPoints, BigDecimal earnMultiplier, boolean active) {

  /**
   * Checks the tier.
   *
   * @throws IllegalArgumentException if the threshold is negative or the multiplier under 1
   */
  public Tier {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(earnMultiplier, "earnMultiplier");
    if (minPoints < 0 || earnMultiplier.compareTo(BigDecimal.ONE) < 0) {
      throw new IllegalArgumentException("A tier needs 0 or more points and a multiplier of 1+");
    }
  }

  /**
   * The tier qualifying points reach: the active tier with the highest threshold at or under them.
   *
   * @param tiers the program's tiers
   * @param qualifyingPoints the member's qualifying points; below zero counts as zero
   * @return the tier, or empty when none is reached
   */
  public static Optional<Tier> reachedWith(Collection<Tier> tiers, int qualifyingPoints) {
    int points = Math.max(qualifyingPoints, 0);
    return tiers.stream()
        .filter(tier -> tier.active && tier.minPoints <= points)
        .max(Comparator.comparingInt(Tier::minPoints));
  }

  /**
   * The next tier to reach: the active tier with the lowest threshold above the qualifying points.
   *
   * @param tiers the program's tiers
   * @param qualifyingPoints the member's qualifying points; below zero counts as zero
   * @return the tier, or empty when the member is at the top
   */
  public static Optional<Tier> nextAfter(Collection<Tier> tiers, int qualifyingPoints) {
    int points = Math.max(qualifyingPoints, 0);
    return tiers.stream()
        .filter(tier -> tier.active && tier.minPoints > points)
        .min(Comparator.comparingInt(Tier::minPoints));
  }

  /**
   * The tier in force for a member: the tier staff set while it lasts and is active, otherwise the
   * tier their points reach. Legacy showed no tier at all when the tier staff set was later
   * deactivated; here the member falls back to the tier their points reach.
   *
   * @param reached the tier the member's points reach
   * @param override the tier staff set
   * @param overrideUntil when the tier staff set ends, or {@code null} for until cleared
   * @param now the time of the check
   * @return the tier, or empty for none
   */
  public static Optional<Tier> inForce(
      Optional<Tier> reached, Optional<Tier> override, Instant overrideUntil, Instant now) {
    boolean overrideLasts = overrideUntil == null || overrideUntil.isAfter(now);
    return override.filter(tier -> tier.active && overrideLasts).or(() -> reached);
  }

  /**
   * Whether a member meets a minimum tier. With tiers off, or no minimum, everyone meets it. A
   * minimum tier that is no longer active is met by no one (KAN-263): archiving or switching off
   * the tier a reward or campaign names must never silently unlock it. Otherwise the member's tier
   * must reach the minimum's threshold.
   *
   * @param minimum the minimum tier, or {@code null} for none
   * @param memberTier the member's tier in force; empty for a guest or a member with no tier
   * @param tiersEnabled whether tiers apply
   * @return true when the member qualifies
   */
  public static boolean meets(Tier minimum, Optional<Tier> memberTier, boolean tiersEnabled) {
    if (!tiersEnabled || minimum == null) {
      return true;
    }
    if (!minimum.active) {
      return false;
    }
    return memberTier.filter(tier -> tier.minPoints >= minimum.minPoints).isPresent();
  }
}
