package dev.manish.dishpatch.coupon.domain;

import dev.manish.dishpatch.coupon.DiscountOffer;
import dev.manish.dishpatch.coupon.DiscountOffer.Dishes;
import dev.manish.dishpatch.coupon.DiscountOffer.Schedule;
import dev.manish.dishpatch.coupon.domain.AutomaticDiscountTarget.Kind;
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
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
 * A discount that comes off an order by itself when the order fits, without a code (KAN-519).
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "automatic_discounts")
public class AutomaticDiscount extends TenantOwnedEntity {

  /** The longest name that fits a line of a receipt and of a cart. */
  public static final int NAME_MAX = 60;

  @Column(nullable = false)
  private String name;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private DiscountOffer.Type type;

  private BigDecimal percentOff;
  private BigDecimal amountOff;
  private UUID freeItemId;
  private BigDecimal minimumSpend;
  private BigDecimal maximumDiscount;
  private Integer buyQuantity;
  private Integer getQuantity;
  private Integer maxPerOrder;

  // ISO day numbers, 1 for Monday to 7 for Sunday; null for every day.
  @JdbcTypeCode(SqlTypes.ARRAY)
  private List<Short> daysOfWeek;

  private LocalTime startsAt;
  private LocalTime endsAt;
  private LocalDate startsOn;
  private LocalDate endsOn;

  @Column(nullable = false)
  private boolean onWebsite;

  @Column(nullable = false)
  private boolean onTill;

  @Column(nullable = false)
  private Instant activeSince;

  private Instant archivedAt;

  @OneToMany(mappedBy = "discount", cascade = CascadeType.ALL, orphanRemoval = true)
  @BatchSize(size = 100)
  // The targets have no version of their own, so changing them raises the discount's.
  @OptimisticLock(excluded = false)
  private Set<AutomaticDiscountTarget> targets = new HashSet<>();

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected AutomaticDiscount() {}

  /**
   * Creates a discount that is switched on.
   *
   * @param draft the discount as the owner writes it
   * @return the discount, not yet saved
   */
  public static AutomaticDiscount create(Draft draft) {
    AutomaticDiscount discount = new AutomaticDiscount();
    discount.change(draft);
    return discount;
  }

  /**
   * Replaces everything about it. What was ordered before keeps what it got.
   *
   * @param draft the discount as it is to be, from {@link DiscountOffer#since} on
   */
  public void change(Draft draft) {
    DiscountOffer offer = draft.offer();
    name = draft.name();
    type = offer.type();
    percentOff = offer.percentOff();
    amountOff = offer.amountOff();
    freeItemId = offer.freeItemId();
    minimumSpend = offer.minimumSpend();
    maximumDiscount = offer.maximumDiscount();
    buyQuantity = offer.buyQuantity();
    getQuantity = offer.getQuantity();
    maxPerOrder = offer.maxPerOrder();
    Schedule schedule = offer.schedule();
    daysOfWeek =
        schedule.days().isEmpty()
            ? null
            : schedule.days().stream().sorted().map(day -> (short) day.getValue()).toList();
    startsAt = schedule.startsAt();
    endsAt = schedule.endsAt();
    startsOn = schedule.startsOn();
    endsOn = schedule.endsOn();
    onWebsite = draft.onWebsite();
    onTill = draft.onTill();
    activeSince = stored(offer.since());
    Map<Kind, Set<UUID>> wanted = new EnumMap<>(Kind.class);
    wanted.put(Kind.LOCATION, draft.locations());
    wanted.put(Kind.ITEM, offer.dishes().items());
    wanted.put(Kind.CATEGORY, offer.dishes().categories());
    wanted.put(Kind.GET_ITEM, offer.cheaperDishes().items());
    wanted.put(Kind.GET_CATEGORY, offer.cheaperDishes().categories());
    // Keeps the targets that stay, so none is removed and added again in one flush.
    targets.removeIf(target -> !wanted.get(target.getKind()).contains(target.target()));
    wanted.forEach((kind, ids) -> {
      Set<UUID> kept = targets(kind);
      ids.stream()
          .filter(id -> !kept.contains(id))
          .forEach(id -> targets.add(new AutomaticDiscountTarget(this, kind, id)));
    });
  }

  /**
   * Switches it off. Doing it twice changes nothing.
   *
   * @param now the time of the change
   */
  public void archive(Instant now) {
    if (archivedAt == null) {
      archivedAt = stored(now);
    }
  }

  /**
   * Switches it on again, for what is ordered from now on.
   *
   * @param now the time of the change
   */
  public void restore(Instant now) {
    if (archivedAt != null) {
      archivedAt = null;
      activeSince = stored(now);
    }
  }

  /**
   * Everything about it, as an owner writes it.
   *
   * @return the draft
   */
  public Draft draft() {
    return new Draft(name, offer(), targets(Kind.LOCATION), onWebsite, onTill);
  }

  /**
   * Its terms since they are like this.
   *
   * @return the offer
   */
  public DiscountOffer offer() {
    Set<DayOfWeek> days =
        daysOfWeek == null
            ? Set.of()
            : daysOfWeek.stream().map(DayOfWeek::of).collect(Collectors.toUnmodifiableSet());
    return new DiscountOffer(
        type,
        percentOff,
        amountOff,
        freeItemId,
        minimumSpend,
        maximumDiscount,
        buyQuantity,
        getQuantity,
        maxPerOrder,
        new Dishes(targets(Kind.ITEM), targets(Kind.CATEGORY)),
        new Dishes(targets(Kind.GET_ITEM), targets(Kind.GET_CATEGORY)),
        new Schedule(days, startsAt, endsAt, startsOn, endsOn),
        activeSince);
  }

  /**
   * Whether orders of a kind get it.
   *
   * @param locationId the order's location
   * @param till whether staff take the order
   * @return true when it is switched on there
   */
  public boolean isFor(UUID locationId, boolean till) {
    Set<UUID> locations = targets(Kind.LOCATION);
    return archivedAt == null
        && (till ? onTill : onWebsite)
        && (locations.isEmpty() || locations.contains(locationId));
  }

  /**
   * Until when an offer that an order got counts for what is ordered.
   *
   * @param given the offer
   * @return when it was changed or switched off, or empty while it is still like this
   */
  public Optional<Instant> endOf(DiscountOffer given) {
    return activeSince.isAfter(given.since())
        ? Optional.of(activeSince)
        : Optional.ofNullable(archivedAt);
  }

  /**
   * When it was switched off.
   *
   * @return the time, or empty while it is on
   */
  public Optional<Instant> getArchivedAt() {
    return Optional.ofNullable(archivedAt);
  }

  /**
   * The version for optimistic locking, sent as the {@code ETag}.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  private Set<UUID> targets(Kind kind) {
    return targets.stream()
        .filter(target -> target.getKind() == kind)
        .map(AutomaticDiscountTarget::target)
        .collect(Collectors.toUnmodifiableSet());
  }

  /** As the database keeps it, so an offer read back has the time of the one an order got. */
  private static Instant stored(Instant at) {
    return at.truncatedTo(ChronoUnit.MICROS);
  }

  /**
   * A discount as an owner writes it.
   *
   * @param name what guests read on their order
   * @param offer what it gives and when
   * @param locations where it runs; empty for every location
   * @param onWebsite whether orders from the website and the app get it
   * @param onTill whether orders that staff take get it
   */
  public record Draft(
      String name, DiscountOffer offer, Set<UUID> locations, boolean onWebsite, boolean onTill) {

    /**
     * Strips the name and copies the locations.
     *
     * @throws IllegalArgumentException if the name is blank or too long, or no order gets it
     */
    public Draft {
      name = Objects.requireNonNull(name, "name").strip();
      if (name.isEmpty() || name.length() > NAME_MAX) {
        throw new IllegalArgumentException("A name is 1 to %d characters".formatted(NAME_MAX));
      }
      Objects.requireNonNull(offer, "offer");
      locations = Set.copyOf(locations);
      if (!onWebsite && !onTill) {
        throw new IllegalArgumentException("A discount is for the website, the till or both");
      }
    }
  }
}
