package dev.manish.dishpatch.coupon.domain;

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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.OptimisticLock;

/**
 * A coupon code a restaurant gives out, with its terms and limits. The code is matched without
 * regard to case and is unique in the tenant without regard to case.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "coupons")
public class Coupon extends TenantOwnedEntity {

  private static final int CODE_MAX = 50;
  private static final int DESCRIPTION_MAX = 500;

  @Column(nullable = false)
  private String code;

  private String description;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private CouponType type;

  private BigDecimal percentOff;
  private BigDecimal amountOff;
  private BigDecimal minimumSpend;
  private UUID freeItemId;
  private BigDecimal maximumDiscount;
  private BigDecimal minimumOrder;

  @Column(nullable = false)
  private Instant validFrom;

  private Instant validUntil;
  private Integer maxUses;

  // Raised and lowered by one conditional statement in the order transaction (KAN-103).
  @Column(nullable = false, insertable = false, updatable = false)
  private int usesCount;

  private Integer maxUsesPerCustomer;

  @Column(nullable = false)
  private boolean firstOrderOnly;

  private Instant archivedAt;

  // Only for a code that is for one guest (KAN-515).
  private String guestEmail;

  @OneToMany(mappedBy = "coupon", cascade = CascadeType.ALL, orphanRemoval = true)
  // A page of coupons loads its limits in one query per batch, not one per coupon.
  @BatchSize(size = 100)
  // The limits have no version of their own, so changing them raises the coupon's.
  @OptimisticLock(excluded = false)
  private List<CouponScope> scopes = new ArrayList<>();

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected Coupon() {}

  private Coupon(String code, String description, CouponTerms terms) {
    this.code = code(code);
    this.description = description(description);
    apply(terms);
  }

  /**
   * Creates a coupon that orders can use within its dates.
   *
   * @param code the code, without spaces, up to 50 characters
   * @param description a note for staff; blank for none
   * @param terms what it gives and when
   * @param scopes who and what it is limited to
   * @return the coupon
   * @throws IllegalArgumentException if the code or description does not fit
   */
  public static Coupon create(
      String code, String description, CouponTerms terms, CouponScopes scopes) {
    Coupon coupon = new Coupon(code, description, terms);
    coupon.limitTo(scopes);
    return coupon;
  }

  /**
   * Creates a coupon that one guest can use once (KAN-515), with or without an account.
   *
   * @param code the code
   * @param description what it was given for
   * @param terms what it gives and when; one use in all
   * @param guestEmail the guest's address, in any case
   * @return the coupon
   */
  public static Coupon forGuest(
      String code, String description, CouponTerms terms, String guestEmail) {
    Coupon coupon = create(code, description, terms, CouponScopes.OPEN);
    coupon.guestEmail = guestEmail.strip().toLowerCase(Locale.ROOT);
    return coupon;
  }

  /**
   * Replaces the code, terms and limits. Orders that already used the coupon keep what they got.
   *
   * @param code the code, without spaces, up to 50 characters
   * @param description a note for staff; blank for none
   * @param terms what it gives and when
   * @param scopes who and what it is limited to
   * @throws IllegalArgumentException if the code or description does not fit
   */
  public void change(String code, String description, CouponTerms terms, CouponScopes scopes) {
    this.code = code(code);
    this.description = description(description);
    apply(terms);
    limitTo(scopes);
  }

  /**
   * Archives the coupon, so no order can use it. Archiving an archived coupon changes nothing.
   *
   * @param now the time of the change
   */
  public void archive(Instant now) {
    if (archivedAt == null) {
      archivedAt = now;
    }
  }

  /** Brings an archived coupon back, so orders can use it within its dates and limits again. */
  public void restore() {
    archivedAt = null;
  }

  /**
   * The code as the restaurant wrote it.
   *
   * @return the code
   */
  public String getCode() {
    return code;
  }

  /**
   * The note for staff.
   *
   * @return the description, or empty for none
   */
  public Optional<String> getDescription() {
    return Optional.ofNullable(description);
  }

  /**
   * When the coupon was archived.
   *
   * @return the time, or empty while orders can use it
   */
  public Optional<Instant> getArchivedAt() {
    return Optional.ofNullable(archivedAt);
  }

  /**
   * The one guest it is for.
   *
   * @return their address in lower case, or empty for a coupon that isn't for one guest
   */
  public Optional<String> getGuestEmail() {
    return Optional.ofNullable(guestEmail);
  }

  /**
   * The version for optimistic locking, sent as the {@code ETag}.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  /**
   * Whether the coupon is archived, so no order can use it.
   *
   * @return true when archived
   */
  public boolean isArchived() {
    return archivedAt != null;
  }

  /**
   * The uses all orders hold now, as last read.
   *
   * @return the count
   */
  public int getUsesCount() {
    return usesCount;
  }

  /**
   * What the coupon gives and when.
   *
   * @return the terms
   */
  public CouponTerms terms() {
    return new CouponTerms(
        type,
        percentOff,
        amountOff,
        minimumSpend,
        freeItemId,
        maximumDiscount,
        minimumOrder,
        validFrom,
        validUntil,
        maxUses,
        maxUsesPerCustomer,
        firstOrderOnly);
  }

  /**
   * Who and what the coupon is limited to.
   *
   * @return the limits by kind
   */
  public CouponScopes scopes() {
    Map<ScopeKind, Set<UUID>> byKind =
        scopes.stream()
            .collect(
                Collectors.groupingBy(
                    CouponScope::getKind,
                    Collectors.mapping(CouponScope::target, Collectors.toSet())));
    return new CouponScopes(
        byKind.getOrDefault(ScopeKind.LOCATION, Set.of()),
        byKind.getOrDefault(ScopeKind.CUSTOMER, Set.of()),
        byKind.getOrDefault(ScopeKind.ITEM, Set.of()),
        byKind.getOrDefault(ScopeKind.CATEGORY, Set.of()));
  }

  private void apply(CouponTerms terms) {
    type = terms.type();
    percentOff = terms.percentOff();
    amountOff = terms.amountOff();
    minimumSpend = terms.minimumSpend();
    freeItemId = terms.freeItemId();
    maximumDiscount = terms.maximumDiscount();
    minimumOrder = terms.minimumOrder();
    validFrom = terms.validFrom();
    validUntil = terms.validUntil();
    maxUses = terms.maxUses();
    maxUsesPerCustomer = terms.maxUsesPerCustomer();
    firstOrderOnly = terms.firstOrderOnly();
  }

  /**
   * Keeps the limits that stay and adds or removes only the others. Hibernate inserts before it
   * deletes, so dropping a limit and adding it back would trip the unique constraint.
   */
  private void limitTo(CouponScopes limits) {
    Map<ScopeKind, Set<UUID>> wanted =
        Map.of(
            ScopeKind.LOCATION, limits.locations(),
            ScopeKind.CUSTOMER, limits.customers(),
            ScopeKind.ITEM, limits.items(),
            ScopeKind.CATEGORY, limits.categories());
    scopes.removeIf(scope -> !wanted.get(scope.getKind()).contains(scope.target()));
    wanted.forEach((kind, targets) ->
        targets.stream()
            .filter(target ->
                scopes.stream().noneMatch(s -> s.getKind() == kind && s.target().equals(target)))
            .forEach(target -> scopes.add(new CouponScope(this, kind, target))));
  }

  private static String code(String code) {
    String trimmed = Objects.requireNonNull(code, "code").strip();
    if (trimmed.isEmpty()
        || trimmed.length() > CODE_MAX
        || trimmed.chars().anyMatch(Character::isWhitespace)) {
      throw new IllegalArgumentException("A code is 1 to 50 characters without spaces");
    }
    return trimmed;
  }

  private static String description(String description) {
    if (description == null || description.isBlank()) {
      return null;
    }
    String trimmed = description.strip();
    if (trimmed.length() > DESCRIPTION_MAX) {
      throw new IllegalArgumentException("A description is at most 500 characters");
    }
    return trimmed;
  }
}
