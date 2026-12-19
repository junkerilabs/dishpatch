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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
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

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private CouponStatus status;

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

  @OneToMany(mappedBy = "coupon", cascade = CascadeType.ALL, orphanRemoval = true)
  // The limits have no version of their own, so changing them raises the coupon's.
  @OptimisticLock(excluded = false)
  private List<CouponScope> scopes = new ArrayList<>();

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected Coupon() {}

  private Coupon(String code, String description, CouponTerms terms) {
    this.code = code(code);
    this.description = description(description);
    this.status = CouponStatus.ACTIVE;
    apply(terms);
  }

  /**
   * Creates an active coupon.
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
   * Whether the coupon is switched on.
   *
   * @return the status
   */
  public CouponStatus getStatus() {
    return status;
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

  private void limitTo(CouponScopes limits) {
    scopes.clear();
    limits.locations().forEach(id -> scopes.add(new CouponScope(this, ScopeKind.LOCATION, id)));
    limits.customers().forEach(id -> scopes.add(new CouponScope(this, ScopeKind.CUSTOMER, id)));
    limits.items().forEach(id -> scopes.add(new CouponScope(this, ScopeKind.ITEM, id)));
    limits.categories().forEach(id -> scopes.add(new CouponScope(this, ScopeKind.CATEGORY, id)));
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
