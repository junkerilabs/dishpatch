package dev.manish.dishpatch.coupon.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.coupon.CouponCheck;
import dev.manish.dishpatch.coupon.CouponErrorCode;
import dev.manish.dishpatch.coupon.CouponLine;
import dev.manish.dishpatch.coupon.domain.Coupon;
import dev.manish.dishpatch.coupon.domain.CouponRules;
import dev.manish.dishpatch.coupon.domain.CouponScopes;
import dev.manish.dishpatch.coupon.domain.CouponTerms;
import dev.manish.dishpatch.coupon.domain.CouponType;
import dev.manish.dishpatch.coupon.infrastructure.CouponRepository;
import dev.manish.dishpatch.coupon.infrastructure.CouponUses;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.ScenarioColumns;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.aggregator.ArgumentsAccessor;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.springframework.test.util.ReflectionTestUtils;

/** Runs the golden coupon scenarios (KAN-191) against the coupon check and discount rules. */
class CouponScenarioTest {

  private static final String DISCOUNTS = "/scenarios/coupons/discounts.csv";
  private static final String ELIGIBILITY = "/scenarios/coupons/eligibility.csv";
  private static final String DISCOUNTS_CORRECTED = "/scenarios/coupons/discounts-corrected.csv";
  private static final Instant NOW = OffsetDateTime.parse("2027-03-15T12:00:00-04:00").toInstant();
  private static final UUID LOCATION = UUID.randomUUID();
  private static final UUID CUSTOMER = UUID.randomUUID();
  private static final UUID ITEM = UUID.randomUUID();
  private static final UUID CATEGORY = UUID.randomUUID();

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = DISCOUNTS, numLinesToSkip = 1)
  void discounts(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(DISCOUNTS);
    CouponType type = CouponType.valueOf(columns.get(row, "type"));
    UUID freeItem = UUID.randomUUID();
    CouponTerms terms =
        new CouponTerms(
            type,
            decimal(columns, row, "percentage_off").orElse(null),
            decimal(columns, row, "fixed_amount_off")
                .or(() -> decimal(columns, row, "get_amount_off"))
                .orElse(null),
            decimal(columns, row, "minimum_spend").orElse(null),
            type == CouponType.FREE_ITEM ? freeItem : null,
            decimal(columns, row, "maximum_discount_amount").orElse(null),
            null,
            NOW,
            null,
            null,
            null,
            false);
    Money subtotal = Money.of(columns.get(row, "subtotal"), "USD");
    boolean freeItemInCart =
        columns.find(row, "free_item_in_cart").map(Boolean::parseBoolean).orElse(false);
    Money basePrice =
        columns.find(row, "free_item_base_price").map(p -> Money.of(p, "USD")).orElse(subtotal);
    CouponLine line =
        new CouponLine(freeItemInCart ? freeItem : ITEM, CATEGORY, basePrice, subtotal);

    assertThat(CouponRules.discount(terms, CouponScopes.OPEN, List.of(line)))
        .isEqualTo(Money.of(columns.get(row, "expected_discount"), "USD"));
  }

  @ParameterizedTest(name = "{0} (BR-024)")
  @CsvFileSource(resources = DISCOUNTS_CORRECTED, numLinesToSkip = 1)
  @Tag("corrected-expectation")
  void zeroDiscount_isRefusedInsteadOfSpendingOneUse(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(DISCOUNTS_CORRECTED);
    CouponType type = CouponType.valueOf(columns.get(row, "type"));
    UUID freeItem = UUID.randomUUID();
    CouponErrorCode expected = CouponErrorCode.valueOf(columns.get(row, "expected_refusal"));
    CouponTerms terms;
    try {
      terms =
          new CouponTerms(
              type,
              decimal(columns, row, "percentage_off").orElse(null),
              decimal(columns, row, "fixed_amount_off")
                  .or(() -> decimal(columns, row, "get_amount_off"))
                  .orElse(null),
              decimal(columns, row, "minimum_spend").orElse(null),
              type == CouponType.FREE_ITEM ? freeItem : null,
              decimal(columns, row, "maximum_discount_amount").orElse(null),
              null,
              NOW,
              null,
              1,
              null,
              false);
    } catch (DomainException refusedAtSave) {
      // A coupon that takes nothing off (0%, $0) never gets saved (KAN-264). Each row names the
      // refusal it expects, so a row meant to reach the check cannot pass by failing here.
      assertThat(refusedAtSave.code()).isEqualTo(expected);
      return;
    }
    assertThat(expected).isEqualTo(CouponErrorCode.COUPON_NO_DISCOUNT);
    Money subtotal = Money.of(columns.get(row, "subtotal"), "USD");
    boolean freeItemInCart =
        columns.find(row, "free_item_in_cart").map(Boolean::parseBoolean).orElse(false);
    Money basePrice =
        columns
            .find(row, "free_item_base_price")
            .map(price -> Money.of(price, "USD"))
            .orElse(subtotal);
    CouponCheck check =
        new CouponCheck(
            "SAVE",
            LOCATION,
            Optional.of(CUSTOMER),
            true,
            List.of(
                new CouponLine(freeItemInCart ? freeItem : ITEM, CATEGORY, basePrice, subtotal)));

    assertThat(CouponRules.discount(terms, CouponScopes.OPEN, check.lines()))
        .isEqualTo(Money.of(columns.get(row, "expected_discount"), "USD"));
    assertThat(CouponRules.refusal(false, terms, CouponScopes.OPEN, 0, 0, check, NOW))
        .contains(CouponErrorCode.COUPON_NO_DISCOUNT);
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = ELIGIBILITY, numLinesToSkip = 1)
  void eligibility(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(ELIGIBILITY);
    boolean oneTime = Boolean.parseBoolean(columns.get(row, "one_time"));
    CouponTerms terms =
        new CouponTerms(
            CouponType.PERCENTAGE,
            BigDecimal.TEN,
            null,
            null,
            null,
            null,
            decimal(columns, row, "minimum_order_amount").orElse(null),
            instant(columns.get(row, "valid_from")),
            columns.find(row, "valid_until").map(CouponScenarioTest::instant).orElse(null),
            columns.find(row, "max_uses").map(Integer::valueOf).orElse(null),
            oneTime
                ? Integer.valueOf(1)
                : columns.find(row, "max_uses_per_customer").map(Integer::valueOf).orElse(null),
            false);
    CouponScopes scopes =
        new CouponScopes(
            targets(columns.get(row, "locations"), LOCATION),
            targets(columns.get(row, "customers"), CUSTOMER),
            Set.of(),
            Set.of());
    Coupon coupon = Coupon.create("SAVE10", null, terms, scopes);
    ReflectionTestUtils.setField(coupon, "id", UUID.randomUUID());
    ReflectionTestUtils.setField(
        coupon, "usesCount", Integer.parseInt(columns.get(row, "current_uses")));
    // A legacy inactive or expired status is an archived coupon here; expiry comes from the dates.
    if (!"active".equals(columns.get(row, "status"))) {
      ReflectionTestUtils.setField(coupon, "archivedAt", NOW);
    }
    CouponRepository coupons = mock(CouponRepository.class);
    when(coupons.findByCode("save10"))
        .thenReturn(
            Boolean.parseBoolean(columns.get(row, "code_exists"))
                ? Optional.of(coupon)
                : Optional.empty());
    CouponUses uses = mock(CouponUses.class);
    when(uses.byCustomer(any(), any()))
        .thenReturn(Integer.parseInt(columns.get(row, "prior_uses_by_customer")));
    CouponValidation validation =
        new CouponValidation(coupons, uses, Clock.fixed(NOW, ZoneOffset.UTC));
    boolean signedIn = "signed_in".equals(columns.get(row, "customer"));
    Money subtotal = Money.of(columns.get(row, "subtotal"), "USD");
    CouponCheck check =
        new CouponCheck(
            " save10 ",
            LOCATION,
            signedIn ? Optional.of(CUSTOMER) : Optional.empty(),
            true,
            List.of(new CouponLine(ITEM, CATEGORY, subtotal, subtotal)));

    String outcome = columns.get(row, "outcome");
    if ("ACCEPTED".equals(outcome)) {
      assertThat(validation.check(check).code()).isEqualTo("SAVE10");
    } else {
      assertThatThrownBy(() -> validation.check(check))
          .isInstanceOfSatisfying(
              DomainException.class,
              error ->
                  assertThat(error.code())
                      .isEqualTo(
                          CouponErrorCode.valueOf(
                              "COUPON_%s".formatted(outcome.substring("REJECTED_".length())))));
    }
  }

  /** The ids a scope column names: none for any, this order's or another's otherwise. */
  private static Set<UUID> targets(String cell, UUID thisOne) {
    return switch (cell) {
      case "any" -> Set.of();
      case "this_location", "this_customer" -> Set.of(thisOne);
      default -> Set.of(UUID.randomUUID());
    };
  }

  private static Optional<BigDecimal> decimal(
      ScenarioColumns columns, ArgumentsAccessor row, String column) {
    return columns.find(row, column).map(BigDecimal::new);
  }

  private static Instant instant(String value) {
    return OffsetDateTime.parse(value).toInstant();
  }
}
