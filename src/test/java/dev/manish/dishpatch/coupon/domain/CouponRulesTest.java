package dev.manish.dishpatch.coupon.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.coupon.CouponCheck;
import dev.manish.dishpatch.coupon.CouponErrorCode;
import dev.manish.dishpatch.coupon.CouponLine;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The coupon rules the golden scenarios leave out: item limits and first-order coupons. */
class CouponRulesTest {

  private static final Instant NOW = Instant.parse("2027-03-15T16:00:00Z");
  private static final UUID LOCATION = UUID.randomUUID();
  private static final UUID CUSTOMER = UUID.randomUUID();
  private static final UUID BURGER = UUID.randomUUID();
  private static final UUID COLA = UUID.randomUUID();
  private static final UUID MAINS = UUID.randomUUID();
  private static final UUID DRINKS = UUID.randomUUID();
  private static final List<CouponLine> LINES =
      List.of(
          new CouponLine(BURGER, MAINS, usd("9.50"), usd("20.00")),
          new CouponLine(COLA, DRINKS, usd("2.50"), usd("5.00")));

  @Test
  void discount_isZero_whenNoLineIsEligible() {
    CouponScopes otherItem = scopes(Set.of(UUID.randomUUID()), Set.of());

    assertThat(CouponRules.discount(percent("10"), otherItem, LINES)).isEqualTo(usd("0.00"));
    assertThat(CouponRules.discount(fixed("3.00"), otherItem, LINES)).isEqualTo(usd("0.00"));
  }

  @Test
  void discount_appliesOnlyToTheItemsListed() {
    CouponScopes burgersOnly = scopes(Set.of(BURGER), Set.of());

    assertThat(CouponRules.discount(percent("10"), burgersOnly, LINES)).isEqualTo(usd("2.00"));
  }

  @Test
  void discount_appliesOnlyToTheCategoriesListed() {
    CouponScopes drinksOnly = scopes(Set.of(), Set.of(DRINKS));

    assertThat(CouponRules.discount(fixed("8.00"), drinksOnly, LINES)).isEqualTo(usd("5.00"));
  }

  @Test
  void discount_measuresTheSpendOnTheEligibleLinesOnly() {
    CouponTerms spend30Get5 =
        terms(
            CouponType.SPEND_X_GET_Y, null, new BigDecimal("5.00"), new BigDecimal("21.00"), null);

    assertThat(CouponRules.discount(spend30Get5, scopes(Set.of(BURGER), Set.of()), LINES))
        .isEqualTo(usd("0.00"));
    assertThat(CouponRules.discount(spend30Get5, CouponScopes.OPEN, LINES)).isEqualTo(usd("5.00"));
  }

  @Test
  void discount_givesTheFreeItemWhateverTheItemLimits() {
    CouponTerms freeCola = terms(CouponType.FREE_ITEM, null, null, null, COLA);

    assertThat(CouponRules.discount(freeCola, scopes(Set.of(BURGER), Set.of()), LINES))
        .isEqualTo(usd("2.50"));
  }

  @Test
  void refusal_refusesAnOrderWithNoListedItem() {
    CouponScopes saladsOnly = scopes(Set.of(UUID.randomUUID()), Set.of());

    assertThat(refusal(percent("10"), saladsOnly, Optional.of(CUSTOMER), true))
        .contains(CouponErrorCode.COUPON_NO_ELIGIBLE_ITEMS);
    assertThat(refusal(percent("10"), scopes(Set.of(), Set.of(MAINS)), Optional.empty(), true))
        .isEmpty();
  }

  @Test
  void refusal_keepsFirstOrderCouponsToTheFirstOrder() {
    CouponTerms firstOrder =
        new CouponTerms(
            CouponType.PERCENTAGE,
            BigDecimal.TEN,
            null,
            null,
            null,
            null,
            null,
            NOW,
            null,
            null,
            null,
            true);

    assertThat(refusal(firstOrder, CouponScopes.OPEN, Optional.empty(), true))
        .contains(CouponErrorCode.COUPON_SIGN_IN_REQUIRED);
    assertThat(refusal(firstOrder, CouponScopes.OPEN, Optional.of(CUSTOMER), false))
        .contains(CouponErrorCode.COUPON_FIRST_ORDER_ONLY);
    assertThat(refusal(firstOrder, CouponScopes.OPEN, Optional.of(CUSTOMER), true)).isEmpty();
  }

  private static Optional<CouponErrorCode> refusal(
      CouponTerms terms, CouponScopes scopes, Optional<UUID> customer, boolean firstOrder) {
    return CouponRules.refusal(
        false,
        terms,
        scopes,
        0,
        0,
        new CouponCheck("CODE", LOCATION, customer, firstOrder, LINES),
        NOW);
  }

  private static CouponScopes scopes(Set<UUID> items, Set<UUID> categories) {
    return new CouponScopes(Set.of(), Set.of(), items, categories);
  }

  private static CouponTerms percent(String percent) {
    return terms(CouponType.PERCENTAGE, new BigDecimal(percent), null, null, null);
  }

  private static CouponTerms fixed(String amount) {
    return terms(CouponType.FIXED_AMOUNT, null, new BigDecimal(amount), null, null);
  }

  private static CouponTerms terms(
      CouponType type,
      BigDecimal percentOff,
      BigDecimal amountOff,
      BigDecimal minimumSpend,
      UUID freeItem) {
    return new CouponTerms(
        type,
        percentOff,
        amountOff,
        minimumSpend,
        freeItem,
        null,
        null,
        NOW,
        null,
        null,
        null,
        false);
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
