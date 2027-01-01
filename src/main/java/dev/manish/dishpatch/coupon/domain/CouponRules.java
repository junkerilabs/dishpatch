package dev.manish.dishpatch.coupon.domain;

import dev.manish.dishpatch.coupon.CouponCheck;
import dev.manish.dishpatch.coupon.CouponErrorCode;
import dev.manish.dishpatch.coupon.CouponLine;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Optional;

/**
 * Whether an order may use a coupon, and what it takes off. The only place either is worked out, so
 * a checkout quote and the saved order always agree. Pure: the caller loads the coupon and the
 * customer's earlier uses.
 */
public final class CouponRules {

  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

  private CouponRules() {}

  /**
   * Finds the first reason an order cannot use a coupon, checked in the order of {@link
   * CouponErrorCode}.
   *
   * @param archived whether the coupon is archived
   * @param terms the coupon's terms
   * @param scopes who and what the coupon is limited to
   * @param usesCount the uses all orders hold now
   * @param customerUses the uses this customer holds now; zero for a guest
   * @param check the order
   * @param now the time of the check
   * @return the reason, or empty when the order may use the coupon
   */
  public static Optional<CouponErrorCode> refusal(
      boolean archived,
      CouponTerms terms,
      CouponScopes scopes,
      int usesCount,
      int customerUses,
      CouponCheck check,
      Instant now) {
    if (archived
        || now.isBefore(terms.validFrom())
        || (terms.validUntil() != null && now.isAfter(terms.validUntil()))
        || (terms.maxUses() != null && usesCount >= terms.maxUses())) {
      return Optional.of(CouponErrorCode.COUPON_NOT_VALID);
    }
    if (!scopes.locations().isEmpty() && !scopes.locations().contains(check.locationId())) {
      return Optional.of(CouponErrorCode.COUPON_WRONG_LOCATION);
    }
    Optional<CouponErrorCode> customerRefusal = customerRefusal(terms, scopes, customerUses, check);
    if (customerRefusal.isPresent()) {
      return customerRefusal;
    }
    return orderRefusal(terms, scopes, check.lines());
  }

  /**
   * Whether an order that holds a coupon may keep it once its dishes changed.
   *
   * @param terms the coupon's terms
   * @param scopes who and what the coupon is limited to
   * @param lines the order's lines now, at least one, in one currency
   * @return true while the coupon takes something off them
   */
  public static boolean fits(CouponTerms terms, CouponScopes scopes, List<CouponLine> lines) {
    return orderRefusal(terms, scopes, lines).isEmpty();
  }

  /** Why what is on the order keeps it from using the coupon, whoever ordered it and when. */
  private static Optional<CouponErrorCode> orderRefusal(
      CouponTerms terms, CouponScopes scopes, List<CouponLine> lines) {
    Money subtotal = sum(lines, lines.getFirst().lineTotal().currency());
    if (terms.minimumOrder() != null && subtotal.amount().compareTo(terms.minimumOrder()) < 0) {
      return Optional.of(CouponErrorCode.COUPON_MINIMUM_ORDER);
    }
    if (scopes.limitsItems() && eligibleLines(scopes, lines).isEmpty()) {
      return Optional.of(CouponErrorCode.COUPON_NO_ELIGIBLE_ITEMS);
    }
    // A coupon that takes nothing off (spend not reached, free item absent, zero terms) is
    // refused rather than accepted for $0, so a limited use is never burned for nothing (BR-024).
    if (discount(terms, scopes, lines).amount().signum() == 0) {
      return Optional.of(CouponErrorCode.COUPON_NO_DISCOUNT);
    }
    return Optional.empty();
  }

  /**
   * What a coupon takes off an order it may use: worked out on the eligible lines, capped by the
   * coupon's maximum discount and never more than the subtotal. A percentage rounds down to the
   * cent (BR-011).
   *
   * @param terms the coupon's terms
   * @param scopes who and what the coupon is limited to
   * @param lines the order's lines, at least one, in one currency
   * @return the discount, zero or more
   */
  public static Money discount(CouponTerms terms, CouponScopes scopes, List<CouponLine> lines) {
    Currency currency = lines.getFirst().lineTotal().currency();
    Money subtotal = sum(lines, currency);
    Money base =
        terms.type() == CouponType.FREE_ITEM ? subtotal : sum(eligible(scopes, lines), currency);
    Money discount =
        switch (terms.type()) {
          case PERCENTAGE -> percentage(base, terms.percentOff());
          case FIXED_AMOUNT -> money(terms.amountOff(), base);
          case SPEND_X_GET_Y ->
              base.amount().compareTo(terms.minimumSpend()) >= 0
                  ? money(terms.amountOff(), base)
                  : Money.zero(base.currency());
          case FREE_ITEM ->
              lines.stream()
                  .filter(line -> line.itemId().equals(terms.freeItemId()))
                  .map(CouponLine::basePrice)
                  .findFirst()
                  .orElse(Money.zero(base.currency()));
        };
    if (terms.maximumDiscount() != null) {
      discount = smaller(discount, money(terms.maximumDiscount(), base));
    }
    return smaller(discount, base);
  }

  private static Optional<CouponErrorCode> customerRefusal(
      CouponTerms terms, CouponScopes scopes, int customerUses, CouponCheck check) {
    boolean targeted = !scopes.customers().isEmpty();
    if (check.customerId().isEmpty()) {
      return targeted || terms.needsCustomer()
          ? Optional.of(CouponErrorCode.COUPON_SIGN_IN_REQUIRED)
          : Optional.empty();
    }
    if (targeted && !scopes.customers().contains(check.customerId().get())) {
      return Optional.of(CouponErrorCode.COUPON_NOT_FOR_CUSTOMER);
    }
    Integer perCustomer = terms.maxUsesPerCustomer();
    if (perCustomer != null && customerUses >= perCustomer) {
      return Optional.of(
          perCustomer == 1
              ? CouponErrorCode.COUPON_ALREADY_USED
              : CouponErrorCode.COUPON_CUSTOMER_LIMIT);
    }
    if (terms.firstOrderOnly() && !check.firstOrder()) {
      return Optional.of(CouponErrorCode.COUPON_FIRST_ORDER_ONLY);
    }
    return Optional.empty();
  }

  /** The lines a coupon limited to items or categories applies to; every line when it is not. */
  private static List<CouponLine> eligible(CouponScopes scopes, List<CouponLine> lines) {
    return scopes.limitsItems() ? eligibleLines(scopes, lines) : lines;
  }

  private static List<CouponLine> eligibleLines(CouponScopes scopes, List<CouponLine> lines) {
    return lines.stream()
        .filter(line ->
            scopes.items().contains(line.itemId())
                || scopes.categories().contains(line.categoryId()))
        .toList();
  }

  /** Adds up line totals; no lines, as when none is eligible, add up to zero. */
  private static Money sum(List<CouponLine> lines, Currency currency) {
    Money total = Money.zero(currency);
    for (CouponLine line : lines) {
      total = total.plus(line.lineTotal());
    }
    return total;
  }

  private static Money percentage(Money base, BigDecimal percentOff) {
    BigDecimal amount =
        base.amount()
            .multiply(percentOff)
            .divide(HUNDRED, base.currency().getDefaultFractionDigits(), RoundingMode.DOWN);
    return new Money(amount, base.currency());
  }

  private static Money money(BigDecimal amount, Money like) {
    return new Money(amount, like.currency());
  }

  private static Money smaller(Money a, Money b) {
    return a.isGreaterThan(b) ? b : a;
  }
}
