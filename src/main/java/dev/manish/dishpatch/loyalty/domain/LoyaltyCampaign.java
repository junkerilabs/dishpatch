package dev.manish.dishpatch.loyalty.domain;

import dev.manish.dishpatch.loyalty.domain.LoyaltyCampaignScope.Kind;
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
import java.time.DayOfWeek;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.OptimisticLock;
import org.hibernate.type.SqlTypes;

/**
 * A campaign that adds points to orders, or a birthday bonus (KAN-131). Archived rather than
 * deleted, so the bonuses it paid keep pointing at it; a restored campaign comes back paused.
 *
 * <p>Campaigns may overlap freely; the rules engine decides what an order gets when several apply
 * (ADR 0018): the best single multiplier, every item bonus, the biggest first-order bonus.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "loyalty_campaigns")
public class LoyaltyCampaign extends TenantOwnedEntity {

  @Column(nullable = false)
  private String name;

  private String description;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private Campaign.Type type;

  private BigDecimal multiplier;

  private Integer bonusPoints;

  // ISO day numbers, 1 for Monday to 7 for Sunday; null for every day.
  @JdbcTypeCode(SqlTypes.ARRAY)
  private List<Short> daysOfWeek;

  private Instant startsAt;

  private Instant endsAt;

  private UUID minTierId;

  @Column(nullable = false)
  private boolean active;

  private Instant archivedAt;

  @Column(updatable = false)
  private UUID createdBy;

  @OneToMany(mappedBy = "campaign", cascade = CascadeType.ALL, orphanRemoval = true)
  // Scopes live in their own table, so without this a change to them alone would not raise the
  // version.
  @OptimisticLock(excluded = false)
  // Lists read many at once, so their children load in one query per batch, not one per row.
  @BatchSize(size = 100)
  private Set<LoyaltyCampaignScope> scopes = new HashSet<>();

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected LoyaltyCampaign() {}

  /**
   * Creates a campaign.
   *
   * @param details what it gives, where and when
   * @param createdBy the staff member who created it, or {@code null} for a platform operator
   * @return the campaign, not yet saved
   */
  public static LoyaltyCampaign create(Details details, UUID createdBy) {
    LoyaltyCampaign campaign = new LoyaltyCampaign();
    campaign.createdBy = createdBy;
    campaign.apply(details);
    return campaign;
  }

  /**
   * Replaces the campaign's details.
   *
   * @param details what it gives, where and when
   * @throws IllegalStateException if the campaign is archived
   */
  public void update(Details details) {
    if (isArchived()) {
      throw new IllegalStateException("An archived campaign cannot be changed");
    }
    apply(details);
  }

  /**
   * Archives the campaign: it stops applying, but the bonuses it paid keep pointing at it.
   * Archiving twice keeps the first time.
   *
   * @param now the time of the change
   */
  public void archive(Instant now) {
    if (archivedAt == null) {
      archivedAt = now;
    }
  }

  /** Brings an archived campaign back, paused, so staff check it before it applies again. */
  public void restore() {
    archivedAt = null;
    active = false;
  }

  /**
   * The campaign as the rules see it.
   *
   * @param minTier the campaign's minimum tier, loaded by the caller, or {@code null} for none
   * @return the campaign
   */
  public Campaign toCampaign(Tier minTier) {
    Details details = details();
    return new Campaign(
        getId(),
        name,
        type,
        multiplier,
        bonusPoints,
        details.menuItemIds(),
        details.locationIds(),
        details.daysOfWeek(),
        startsAt,
        endsAt,
        minTier,
        active,
        isArchived());
  }

  /**
   * What the campaign gives, where and when.
   *
   * @return the details
   */
  public Details details() {
    Set<DayOfWeek> days =
        daysOfWeek == null
            ? Set.of()
            : daysOfWeek.stream().map(DayOfWeek::of).collect(Collectors.toUnmodifiableSet());
    return new Details(
        name,
        description,
        type,
        multiplier,
        bonusPoints,
        targets(Kind.ITEM),
        targets(Kind.LOCATION),
        days,
        startsAt,
        endsAt,
        minTierId,
        active);
  }

  /**
   * The staff member who created the campaign.
   *
   * @return the user's id, or empty for a campaign a platform operator created
   */
  public Optional<UUID> getCreatedBy() {
    return Optional.ofNullable(createdBy);
  }

  /**
   * Whether the campaign is archived.
   *
   * @return true when archived
   */
  public boolean isArchived() {
    return archivedAt != null;
  }

  /**
   * When the campaign was archived.
   *
   * @return the time, or empty when it is not archived
   */
  public Optional<Instant> getArchivedAt() {
    return Optional.ofNullable(archivedAt);
  }

  /**
   * The optimistic-lock version, raised by every change, the scopes included.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  private Set<UUID> targets(Kind kind) {
    return scopes.stream()
        .filter(scope -> scope.getKind() == kind)
        .map(LoyaltyCampaignScope::target)
        .collect(Collectors.toUnmodifiableSet());
  }

  private void apply(Details details) {
    name = details.name().strip();
    description = details.description();
    type = details.type();
    multiplier = details.multiplier();
    bonusPoints = details.bonusPoints();
    daysOfWeek =
        details.daysOfWeek().isEmpty()
            ? null
            : details.daysOfWeek().stream()
                .sorted()
                .map(day -> (short) day.getValue())
                .collect(Collectors.toCollection(ArrayList::new));
    startsAt = details.startsAt();
    endsAt = details.endsAt();
    minTierId = details.minTierId();
    active = details.active();
    replaceScopes(Kind.ITEM, details.menuItemIds());
    replaceScopes(Kind.LOCATION, details.locationIds());
  }

  /** Keeps the scopes that stay, so none is removed and added again in one flush. */
  private void replaceScopes(Kind kind, Set<UUID> wanted) {
    scopes.removeIf(scope -> scope.getKind() == kind && !wanted.contains(scope.target()));
    Set<UUID> kept = targets(kind);
    wanted.stream()
        .filter(target -> !kept.contains(target))
        .forEach(target -> scopes.add(LoyaltyCampaignScope.of(this, kind, target)));
  }

  /**
   * What a campaign gives, where and when. Only the values its type uses are kept, as legacy did: a
   * multiplier campaign has no bonus or items, the bonus types have no multiplier, only an
   * item-bonus campaign has items, and a birthday campaign, paid by the nightly job, has no days or
   * locations.
   *
   * @param name what members see, 1 to 100 characters
   * @param description more for members, or {@code null}
   * @param type what it gives
   * @param multiplier for a multiplier campaign, above 1 and at most 10
   * @param bonusPoints for the bonus types, at least 1
   * @param menuItemIds for an item-bonus campaign, the items it pays for, at least one
   * @param locationIds the locations it runs at; empty for every location
   * @param daysOfWeek the days it runs, in the order's location's time zone; empty for every day
   * @param startsAt when it starts, or {@code null}
   * @param endsAt when it ends, after the start, or {@code null}
   * @param minTierId the tier a member needs, or {@code null}
   * @param active whether it is switched on
   */
  public record Details(
      String name,
      String description,
      Campaign.Type type,
      BigDecimal multiplier,
      Integer bonusPoints,
      Set<UUID> menuItemIds,
      Set<UUID> locationIds,
      Set<DayOfWeek> daysOfWeek,
      Instant startsAt,
      Instant endsAt,
      UUID minTierId,
      boolean active) {

    private static final BigDecimal MAX_MULTIPLIER = BigDecimal.TEN;

    /**
     * Clears the values the type does not use and checks the rest.
     *
     * @throws IllegalArgumentException if the type's value is missing or out of range, an
     *     item-bonus campaign has no items, or the dates are out of order
     */
    public Details {
      Objects.requireNonNull(name, "name");
      Objects.requireNonNull(type, "type");
      menuItemIds = type == Campaign.Type.ITEM_BONUS ? Set.copyOf(menuItemIds) : Set.of();
      boolean birthday = type == Campaign.Type.BIRTHDAY;
      locationIds = birthday ? Set.of() : Set.copyOf(locationIds);
      daysOfWeek = birthday || daysOfWeek.isEmpty() ? Set.of() : Set.copyOf(daysOfWeek);
      if (type == Campaign.Type.MULTIPLIER) {
        bonusPoints = null;
      } else {
        multiplier = null;
      }
      boolean fits =
          type == Campaign.Type.MULTIPLIER
              ? multiplier != null
                  && multiplier.compareTo(BigDecimal.ONE) > 0
                  && multiplier.compareTo(MAX_MULTIPLIER) <= 0
              : bonusPoints != null && bonusPoints >= 1;
      if (!fits || (type == Campaign.Type.ITEM_BONUS && menuItemIds.isEmpty())) {
        throw new IllegalArgumentException(
            "A %s campaign needs the value of its type".formatted(type));
      }
      if (startsAt != null && endsAt != null && !endsAt.isAfter(startsAt)) {
        throw new IllegalArgumentException("A campaign must end after it starts");
      }
    }
  }
}
