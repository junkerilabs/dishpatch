package dev.manish.dishpatch.loyalty.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.OptimisticLock;

/**
 * A reward in the catalog that members buy with points (KAN-129). Archived rather than deleted, so
 * past redemptions keep pointing at it; a restored reward comes back paused.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "loyalty_rewards")
public class LoyaltyReward extends TenantOwnedEntity {

  @Column(nullable = false)
  private String name;

  private String description;

  private String imageUrl;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private Reward.Type type;

  @Column(nullable = false)
  private int pointsCost;

  private UUID menuItemId;

  private BigDecimal amountOff;

  private Integer percentOff;

  private BigDecimal maxDiscount;

  private BigDecimal minSubtotal;

  private UUID minTierId;

  private Instant startsAt;

  private Instant endsAt;

  private Integer maxRedemptions;

  private Integer maxPerMember;

  @Column(nullable = false)
  private boolean active;

  @Column(nullable = false)
  private int displayOrder;

  private Instant archivedAt;

  @OneToMany(mappedBy = "reward", cascade = CascadeType.ALL, orphanRemoval = true)
  // Locations live in their own table, so without this a change to them alone would not raise
  // the version.
  @OptimisticLock(excluded = false)
  // Lists read many at once, so their children load in one query per batch, not one per row.
  @BatchSize(size = 100)
  private Set<LoyaltyRewardLocation> locations = new HashSet<>();

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected LoyaltyReward() {}

  /**
   * Creates a reward.
   *
   * @param details what it is and when it is offered
   * @return the reward, not yet saved
   */
  public static LoyaltyReward create(Details details) {
    LoyaltyReward reward = new LoyaltyReward();
    reward.apply(details);
    return reward;
  }

  /**
   * Replaces the reward's details.
   *
   * @param details what it is and when it is offered
   * @throws IllegalStateException if the reward is archived
   */
  public void update(Details details) {
    if (isArchived()) {
      throw new IllegalStateException("An archived reward cannot be changed");
    }
    apply(details);
  }

  /**
   * Archives the reward: members can no longer buy it, but past redemptions keep pointing at it.
   * Archiving twice keeps the first time.
   *
   * @param now the time of the change
   */
  public void archive(Instant now) {
    if (archivedAt == null) {
      archivedAt = now;
    }
  }

  /** Brings an archived reward back, paused, so staff check it before members see it again. */
  public void restore() {
    archivedAt = null;
    active = false;
  }

  /**
   * The reward as the rules see it.
   *
   * @param minTier the reward's minimum tier, loaded by the caller, or {@code null} for none
   * @return the reward
   */
  public Reward toReward(Tier minTier) {
    return new Reward(
        getId(),
        name,
        type,
        pointsCost,
        menuItemId,
        amountOff,
        percentOff,
        maxDiscount,
        minSubtotal,
        minTier,
        locationIds(),
        startsAt,
        endsAt,
        maxRedemptions,
        maxPerMember,
        active,
        isArchived());
  }

  /**
   * What the reward is and when it is offered.
   *
   * @return the details
   */
  public Details details() {
    return new Details(
        name,
        description,
        imageUrl,
        type,
        pointsCost,
        menuItemId,
        amountOff,
        percentOff,
        maxDiscount,
        minSubtotal,
        minTierId,
        locationIds(),
        startsAt,
        endsAt,
        maxRedemptions,
        maxPerMember,
        active,
        displayOrder);
  }

  /**
   * Whether the reward is archived.
   *
   * @return true when archived
   */
  public boolean isArchived() {
    return archivedAt != null;
  }

  /**
   * When the reward was archived.
   *
   * @return the time, or empty when it is not archived
   */
  public Optional<Instant> getArchivedAt() {
    return Optional.ofNullable(archivedAt);
  }

  /**
   * The optimistic-lock version, raised by every change, the locations included.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  private Set<UUID> locationIds() {
    return locations.stream()
        .map(LoyaltyRewardLocation::getLocationId)
        .collect(Collectors.toUnmodifiableSet());
  }

  private void apply(Details details) {
    name = details.name().strip();
    description = details.description();
    imageUrl = details.imageUrl();
    type = details.type();
    pointsCost = details.pointsCost();
    menuItemId = details.menuItemId();
    amountOff = details.amountOff();
    percentOff = details.percentOff();
    maxDiscount = details.maxDiscount();
    minSubtotal = details.minSubtotal();
    minTierId = details.minTierId();
    startsAt = details.startsAt();
    endsAt = details.endsAt();
    maxRedemptions = details.maxRedemptions();
    maxPerMember = details.maxPerMember();
    active = details.active();
    displayOrder = details.displayOrder();
    // Locations that stay keep their rows, so none is removed and added again in one flush.
    locations.removeIf(location -> !details.locationIds().contains(location.getLocationId()));
    Set<UUID> kept = locationIds();
    details.locationIds().stream()
        .filter(locationId -> !kept.contains(locationId))
        .forEach(locationId -> locations.add(new LoyaltyRewardLocation(this, locationId)));
  }

  /**
   * What a reward is and when it is offered. Only the value its type uses is kept: the free item,
   * the amount off, or the percent off with its cap; the others are cleared, as legacy did, so
   * switching a reward's type in the UI needs no clean-up.
   *
   * @param name what members see, 1 to 100 characters
   * @param description more for members, or {@code null}
   * @param imageUrl a picture, or {@code null}
   * @param type what it gives
   * @param pointsCost the points it costs, at least 1
   * @param menuItemId for a free item, the item
   * @param amountOff for an amount off, the amount
   * @param percentOff for a percent off, 1 to 100
   * @param maxDiscount for a percent off, the most it takes off, or {@code null}
   * @param minSubtotal the subtotal after the coupon an order needs, or {@code null}
   * @param minTierId the tier a member needs, or {@code null}
   * @param locationIds the locations it is offered at; empty for every location
   * @param startsAt when it is first offered, or {@code null}
   * @param endsAt when it stops being offered, after the start, or {@code null}
   * @param maxRedemptions how often it can be bought in all, or {@code null}
   * @param maxPerMember how often one member can buy it, or {@code null}
   * @param active whether it is switched on
   * @param displayOrder where it shows among rewards, lowest first
   */
  public record Details(
      String name,
      String description,
      String imageUrl,
      Reward.Type type,
      int pointsCost,
      UUID menuItemId,
      BigDecimal amountOff,
      Integer percentOff,
      BigDecimal maxDiscount,
      BigDecimal minSubtotal,
      UUID minTierId,
      Set<UUID> locationIds,
      Instant startsAt,
      Instant endsAt,
      Integer maxRedemptions,
      Integer maxPerMember,
      boolean active,
      int displayOrder) {

    /**
     * Clears the values the type does not use and checks the rest.
     *
     * @throws IllegalArgumentException if the cost is under 1, the type's value is missing, or the
     *     dates are out of order
     */
    public Details {
      Objects.requireNonNull(name, "name");
      Objects.requireNonNull(type, "type");
      locationIds = Set.copyOf(locationIds);
      if (type != Reward.Type.FREE_ITEM) {
        menuItemId = null;
      }
      if (type != Reward.Type.AMOUNT_OFF) {
        amountOff = null;
      }
      if (type != Reward.Type.PERCENT_OFF) {
        percentOff = null;
        maxDiscount = null;
      }
      boolean hasValue =
          switch (type) {
            case FREE_ITEM -> menuItemId != null;
            case AMOUNT_OFF -> amountOff != null;
            case PERCENT_OFF -> percentOff != null;
          };
      if (pointsCost < 1 || !hasValue) {
        throw new IllegalArgumentException(
            "A %s reward needs a cost of 1 or more and the value of its type".formatted(type));
      }
      if (startsAt != null && endsAt != null && !endsAt.isAfter(startsAt)) {
        throw new IllegalArgumentException("A reward must end after it starts");
      }
    }
  }
}
