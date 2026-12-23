package dev.manish.dishpatch.coupon.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.coupon.CouponLine;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Properties every coupon discount keeps, checked on generated coupons and orders from a fixed
 * seed, as {@code OrderPricingPropertiesTest} does for pricing.
 */
class CouponDiscountPropertiesTest {

  private static final int CASES = 500;
  private static final Instant START = Instant.parse("2027-01-01T00:00:00Z");
  private static final UUID MAINS = UUID.randomUUID();
  private static final UUID DRINKS = UUID.randomUUID();

  /** One generated coupon applied to one generated order. */
  record Case(CouponTerms terms, CouponScopes scopes, List<CouponLine> lines) {}

  static Stream<Case> cases() {
    Random random = new Random(20261220L);
    return Stream.generate(() -> generate(random)).limit(CASES);
  }

  @ParameterizedTest
  @MethodSource("cases")
  void discountIsNeverNegativeNorMoreThanTheSubtotal(Case c) {
    Money discount = CouponRules.discount(c.terms(), c.scopes(), c.lines());

    assertThat(discount.isNegative()).isFalse();
    assertThat(discount.isGreaterThan(subtotal(c.lines()))).isFalse();
  }

  @ParameterizedTest
  @MethodSource("cases")
  void discountNeverPassesTheCouponsCap(Case c) {
    Money discount = CouponRules.discount(c.terms(), c.scopes(), c.lines());

    if (c.terms().maximumDiscount() != null) {
      assertThat(discount.amount()).isLessThanOrEqualTo(c.terms().maximumDiscount());
    }
  }

  @ParameterizedTest
  @MethodSource("cases")
  void discountIsInWholeCents(Case c) {
    Money discount = CouponRules.discount(c.terms(), c.scopes(), c.lines());

    assertThat(discount.amount().stripTrailingZeros().scale()).isLessThanOrEqualTo(2);
  }

  @ParameterizedTest
  @MethodSource("cases")
  void percentageRoundsDownToTheCent_onTheEligibleLines(Case c) {
    if (c.terms().type() != CouponType.PERCENTAGE) {
      return;
    }
    Money discount = CouponRules.discount(c.terms(), c.scopes(), c.lines());

    BigDecimal eligible = BigDecimal.ZERO;
    for (CouponLine line : c.lines()) {
      if (applies(c.scopes(), line)) {
        eligible = eligible.add(line.lineTotal().amount());
      }
    }
    BigDecimal exact = eligible.multiply(c.terms().percentOff()).movePointLeft(2);
    BigDecimal expected = exact.setScale(2, RoundingMode.DOWN);
    if (c.terms().maximumDiscount() != null) {
      expected = expected.min(c.terms().maximumDiscount());
    }
    assertThat(discount.amount()).isEqualByComparingTo(expected);
  }

  @ParameterizedTest
  @MethodSource("cases")
  void limitedCouponGivesNothingWhenNoLineIsEligible(Case c) {
    boolean limited = !c.scopes().items().isEmpty() || !c.scopes().categories().isEmpty();
    boolean anyEligible = c.lines().stream().anyMatch(line -> applies(c.scopes(), line));
    if (!limited || anyEligible || c.terms().type() == CouponType.FREE_ITEM) {
      return;
    }

    assertThat(CouponRules.discount(c.terms(), c.scopes(), c.lines()).amount()).isZero();
  }

  private static boolean applies(CouponScopes scopes, CouponLine line) {
    boolean limited = !scopes.items().isEmpty() || !scopes.categories().isEmpty();
    return !limited
        || scopes.items().contains(line.itemId())
        || scopes.categories().contains(line.categoryId());
  }

  private static Money subtotal(List<CouponLine> lines) {
    Money total = Money.zero(lines.getFirst().lineTotal().currency());
    for (CouponLine line : lines) {
      total = total.plus(line.lineTotal());
    }
    return total;
  }

  private static Case generate(Random random) {
    List<CouponLine> lines = new ArrayList<>();
    int count = 1 + random.nextInt(5);
    for (int i = 0; i < count; i++) {
      BigDecimal base = cents(random, 1, 5_000);
      int quantity = 1 + random.nextInt(4);
      BigDecimal modifiers = random.nextBoolean() ? cents(random, 0, 500) : BigDecimal.ZERO;
      BigDecimal lineTotal = base.add(modifiers).multiply(BigDecimal.valueOf(quantity));
      lines.add(
          new CouponLine(
              UUID.randomUUID(),
              random.nextBoolean() ? MAINS : DRINKS,
              Money.of(base.toPlainString(), "USD"),
              Money.of(lineTotal.toPlainString(), "USD")));
    }
    CouponType type = CouponType.values()[random.nextInt(CouponType.values().length)];
    BigDecimal cap = random.nextInt(3) == 0 ? cents(random, 0, 3_000) : null;
    CouponTerms terms =
        switch (type) {
          case PERCENTAGE ->
              terms(type, BigDecimal.valueOf(random.nextInt(101)), null, null, null, cap);
          case FIXED_AMOUNT -> terms(type, null, cents(random, 0, 10_000), null, null, cap);
          case SPEND_X_GET_Y ->
              terms(type, null, cents(random, 0, 5_000), cents(random, 0, 20_000), null, cap);
          case FREE_ITEM -> {
            UUID free =
                random.nextInt(4) == 0
                    ? UUID.randomUUID()
                    : lines.get(random.nextInt(lines.size())).itemId();
            yield terms(type, null, null, null, free, cap);
          }
        };
    CouponScopes scopes =
        switch (random.nextInt(3)) {
          case 0 -> CouponScopes.OPEN;
          case 1 ->
              new CouponScopes(
                  Set.of(),
                  Set.of(),
                  Set.of(
                      random.nextInt(4) == 0
                          ? UUID.randomUUID()
                          : lines.get(random.nextInt(lines.size())).itemId()),
                  Set.of());
          default ->
              new CouponScopes(
                  Set.of(),
                  Set.of(),
                  Set.of(),
                  Set.of(
                      random.nextInt(4) == 0
                          ? UUID.randomUUID()
                          : random.nextBoolean() ? MAINS : DRINKS));
        };
    return new Case(terms, scopes, List.copyOf(lines));
  }

  private static CouponTerms terms(
      CouponType type,
      BigDecimal percentOff,
      BigDecimal amountOff,
      BigDecimal minimumSpend,
      UUID freeItemId,
      BigDecimal maximumDiscount) {
    return new CouponTerms(
        type,
        percentOff,
        amountOff,
        minimumSpend,
        freeItemId,
        maximumDiscount,
        null,
        START,
        null,
        null,
        null,
        false);
  }

  private static BigDecimal cents(Random random, int fromCents, int toCents) {
    return BigDecimal.valueOf(fromCents + random.nextInt(toCents - fromCents + 1), 2);
  }
}
