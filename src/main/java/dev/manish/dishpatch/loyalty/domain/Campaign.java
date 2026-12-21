package dev.manish.dishpatch.loyalty.domain;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * A campaign as the rules see it, and whether it applies to an order. Pure.
 *
 * @param id the campaign's id
 * @param name what members see, also the label of its bonus
 * @param type what it gives
 * @param multiplier for {@link Type#MULTIPLIER}, what it multiplies an order's points by, above 1;
 *     otherwise {@code null}
 * @param bonusPoints for the other types, the points it gives, at least 1; otherwise {@code null}
 * @param menuItemIds for {@link Type#ITEM_BONUS}, the items it pays for each unit of
 * @param locationIds the locations it runs at; empty for every location
 * @param daysOfWeek the days it runs, in the order's location's time zone; empty for every day
 * @param startsAt when it starts, or {@code null} for no start
 * @param endsAt when it ends, exclusive, or {@code null} for no end
 * @param minTier the tier a member needs, or {@code null} for none
 * @param active whether staff have it switched on
 * @param archived whether it is archived
 */
public record Campaign(
    UUID id,
    String name,
    Type type,
    BigDecimal multiplier,
    Integer bonusPoints,
    Set<UUID> menuItemIds,
    Set<UUID> locationIds,
    Set<DayOfWeek> daysOfWeek,
    Instant startsAt,
    Instant endsAt,
    Tier minTier,
    boolean active,
    boolean archived) {

  /**
   * Checks that the campaign has the value its type needs, and copies the sets.
   *
   * @throws IllegalArgumentException if the multiplier or bonus does not fit the type
   */
  public Campaign {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(type, "type");
    menuItemIds = Set.copyOf(menuItemIds);
    locationIds = Set.copyOf(locationIds);
    daysOfWeek = Set.copyOf(daysOfWeek);
    boolean fits =
        type == Type.MULTIPLIER
            ? multiplier != null && multiplier.compareTo(BigDecimal.ONE) > 0 && bonusPoints == null
            : bonusPoints != null && bonusPoints >= 1 && multiplier == null;
    if (!fits) {
      throw new IllegalArgumentException(
          "A %s campaign needs %s"
              .formatted(
                  type, type == Type.MULTIPLIER ? "a multiplier above 1" : "a bonus of 1 or more"));
    }
  }

  /**
   * Where the campaign stands at a time, checked in this order: archived, ended, paused, scheduled,
   * then active.
   *
   * @param now the time
   * @return the status
   */
  public Status status(Instant now) {
    if (archived) {
      return Status.ARCHIVED;
    }
    if (endsAt != null && !now.isBefore(endsAt)) {
      return Status.ENDED;
    }
    if (!active) {
      return Status.PAUSED;
    }
    if (startsAt != null && now.isBefore(startsAt)) {
      return Status.SCHEDULED;
    }
    return Status.ACTIVE;
  }

  /**
   * Whether the campaign adds points to an order: it is active when the order is placed, runs on
   * that day of the week in the location's time zone and at the order's location, and the member
   * meets its minimum tier. Birthday campaigns never apply to orders; the nightly job pays them.
   *
   * @param order the order
   * @param memberTier the member's tier in force; empty for a guest or a member with no tier
   * @param tiersEnabled whether tiers apply
   * @return true when it applies
   */
  public boolean appliesTo(OrderSnapshot order, Optional<Tier> memberTier, boolean tiersEnabled) {
    return type != Type.BIRTHDAY
        && status(order.placedAt()) == Status.ACTIVE
        && (daysOfWeek.isEmpty()
            || daysOfWeek.contains(order.placedAt().atZone(order.zone()).getDayOfWeek()))
        && (locationIds.isEmpty() || locationIds.contains(order.locationId()))
        && Tier.meets(minTier, memberTier, tiersEnabled);
  }

  /** What a campaign gives. */
  public enum Type {
    /** Multiplies an order's points; only the best one applies to an order. */
    MULTIPLIER,
    /** A bonus for each unit of the listed items; every one that applies adds up. */
    ITEM_BONUS,
    /** A bonus on the member's first order; only the biggest one applies. */
    FIRST_ORDER,
    /** A bonus on the member's birthday, paid by the nightly job. */
    BIRTHDAY
  }

  /** Where a campaign stands, as staff see it. */
  public enum Status {
    /** Running now. */
    ACTIVE,
    /** Switched off by staff. */
    PAUSED,
    /** Switched on but not started yet. */
    SCHEDULED,
    /** Past its end. */
    ENDED,
    /** Archived. */
    ARCHIVED
  }
}
