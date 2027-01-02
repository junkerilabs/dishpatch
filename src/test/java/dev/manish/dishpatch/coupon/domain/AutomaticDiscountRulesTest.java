package dev.manish.dishpatch.coupon.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.coupon.AppliedDiscounts;
import dev.manish.dishpatch.coupon.AutomaticDiscounts.Line;
import dev.manish.dishpatch.coupon.AutomaticDiscounts.Ordered;
import dev.manish.dishpatch.coupon.DiscountOffer;
import dev.manish.dishpatch.coupon.DiscountOffer.Dishes;
import dev.manish.dishpatch.coupon.DiscountOffer.Schedule;
import dev.manish.dishpatch.coupon.DiscountOffer.Type;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AutomaticDiscountRulesTest {

  private static final Currency USD = Currency.getInstance("USD");
  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
  private static final Instant LONG_AGO = Instant.parse("2026-01-01T00:00:00Z");

  /** A Monday, 5 PM in New York. */
  private static final Instant NOW = Instant.parse("2027-01-04T22:00:00Z");

  private static final UUID CAKES = UUID.randomUUID();
  private static final UUID DONUTS = UUID.randomUUID();
  private static final UUID CAKE = UUID.randomUUID();
  private static final UUID DONUT = UUID.randomUUID();

  @Test
  void nothingFits_nothingComesOff() {
    assertThat(best(List.of(percent("10", "50.00", Dishes.ALL)), cakes(2)))
        .isEqualTo(AppliedDiscounts.NONE);
    assertThat(best(List.of())).isEqualTo(AppliedDiscounts.NONE);
  }

  @Test
  void spend_countsFoodBeforeTheDiscount() {
    RunningDiscount fiveOffTwenty = amount("5.00", "20.00", Dishes.ALL);

    assertThat(best(List.of(fiveOffTwenty), cakes(4)).total()).isEqualByComparingTo("5.00");
    assertThat(best(List.of(fiveOffTwenty), cakes(3)).total()).isZero();
  }

  @Test
  void wholeOrder_isSharedByWhatEachLineCosts_andNeverMoreThanTheFood() {
    AppliedDiscounts off = best(List.of(amount("4.00", null, Dishes.ALL)), cakes(1), donuts(2));
    assertThat(lines(off)).containsExactly("2.50", "1.50");
    assertThat(off.lines().getFirst().name()).isNull();

    assertThat(best(List.of(amount("40.00", null, Dishes.ALL)), donuts(1)).total())
        .isEqualByComparingTo("1.50");
  }

  @Test
  void percent_isRoundedDown_andCapped() {
    assertThat(best(List.of(percent("15", null, Dishes.ALL)), donuts(1)).total())
        .isEqualByComparingTo("0.22");
    DiscountOffer capped =
        new DiscountOffer(
            Type.PERCENT_OFF,
            new BigDecimal("50"),
            null,
            null,
            null,
            new BigDecimal("3.00"),
            null,
            null,
            null,
            Dishes.ALL,
            Dishes.ALL,
            Schedule.ALWAYS,
            LONG_AGO);
    assertThat(best(List.of(running("Half", capped)), cakes(4)).total())
        .isEqualByComparingTo("3.00");
  }

  @Test
  void amountOffDishes_isOffEachOfThem() {
    AppliedDiscounts off =
        best(List.of(amount("2.00", null, category(DONUTS))), cakes(1), donuts(3));

    // A donut costs 1.50, so no more than that.
    assertThat(lines(off)).containsExactly("0.00", "4.50");
    assertThat(off.lines().get(1).units()).isEqualTo(3);
  }

  @ParameterizedTest
  @CsvSource({"1, 0.00, 0", "2, 5.00, 1", "3, 5.00, 1", "4, 10.00, 2", "5, 10.00, 2"})
  void buyOneGetOne_repeats(int quantity, String off, int free) {
    AppliedDiscounts applied = best(List.of(bogo(1, 1, "100", null, CAKES, null)), cakes(quantity));

    assertThat(applied.total()).isEqualByComparingTo(off);
    if (free > 0) {
      assertThat(applied.lines().getFirst().units()).isEqualTo(free);
    }
  }

  @Test
  void buyOneGetOne_upToItsLimit() {
    assertThat(best(List.of(bogo(1, 1, "100", 1, CAKES, null)), cakes(6)).total())
        .isEqualByComparingTo("5.00");
  }

  /** Square's example: of two cakes and two donuts, one of each is free. */
  @Test
  void buyOneGetOne_pairsTheDearestFirst() {
    RunningDiscount any =
        running("Any", offer(1, 1, "100", null, new Dishes(Set.of(), Set.of(CAKES, DONUTS)), null));

    assertThat(lines(best(List.of(any), cakes(2), donuts(2)))).containsExactly("5.00", "1.50");
    // One of each: the cheaper one is free, in whatever sequence they were ordered.
    assertThat(lines(best(List.of(any), donuts(1), cakes(1)))).containsExactly("1.50", "0.00");
  }

  @Test
  void buyTwoGetOneHalfPrice_ofOtherDishes() {
    RunningDiscount deal = bogo(2, 1, "50", null, DONUTS, CAKES);

    assertThat(lines(best(List.of(deal), cakes(2), donuts(3)))).containsExactly("2.50", "0.00");
    assertThat(best(List.of(deal), cakes(2), donuts(1)).total()).isZero();
  }

  @Test
  void freeDish_stillCostsItsExtras() {
    Line withExtra =
        new Line(
            CAKE, CAKES, money("5.00"), money("6.25"), money("0.00"), List.of(new Ordered(NOW, 2)));

    assertThat(best(List.of(bogo(1, 1, "100", null, CAKES, null)), withExtra).total())
        .isEqualByComparingTo("5.00");
  }

  @Test
  void freeItem_needsTheSpendWithoutIt() {
    RunningDiscount freeDonut = freeItem(DONUT, "10.00");

    assertThat(lines(best(List.of(freeDonut), cakes(2), donuts(2))))
        .containsExactly("0.00", "1.50");
    assertThat(best(List.of(freeDonut), cakes(1), donuts(4)).total()).isZero();
    assertThat(best(List.of(freeDonut), cakes(1), donuts(1)).total()).isZero();
    assertThat(best(List.of(freeDonut), cakes(3)).total()).isZero();
  }

  @Test
  void oneDish_getsOneDiscount_andOthersGetTheirs() {
    AppliedDiscounts both =
        best(
            List.of(percent("20", null, category(CAKES)), amount("0.50", null, category(DONUTS))),
            cakes(1),
            donuts(1));
    assertThat(lines(both)).containsExactly("1.00", "0.50");
    assertThat(both.discounts()).hasSize(2);

    AppliedDiscounts larger =
        best(
            List.of(percent("20", null, category(CAKES)), percent("30", null, category(CAKES))),
            cakes(1));
    assertThat(larger.discounts()).hasSize(1);
    assertThat(larger.total()).isEqualByComparingTo("1.50");
  }

  @Test
  void wholeOrder_joinsNoOther_andTheGuestGetsTheBetterOne() {
    RunningDiscount tenPercent = percent("10", null, Dishes.ALL);
    RunningDiscount bogo = bogo(1, 1, "100", null, CAKES, null);

    assertThat(best(List.of(tenPercent, bogo), cakes(2)).total()).isEqualByComparingTo("5.00");
    AppliedDiscounts all = best(List.of(tenPercent, bogo), cakes(1), donuts(4));
    assertThat(all.total()).isEqualByComparingTo("1.10");
    assertThat(all.discounts()).hasSize(1);
  }

  /** Two discounts need the same cakes: what saves most together is not the largest one first. */
  @Test
  void bestTogether_isNotAlwaysTheLargestFirst() {
    RunningDiscount cakesForCake = bogo(1, 1, "100", 1, CAKES, null);
    RunningDiscount cakeForDonuts = bogo(1, 4, "100", null, CAKES, DONUTS);

    AppliedDiscounts off = best(List.of(cakesForCake, cakeForDonuts), cakes(2), donuts(8));

    // Eight donuts for two cakes are 12.00; a cake for a cake is 5.00 and leaves no cake.
    assertThat(off.total()).isEqualByComparingTo("12.00");
  }

  @Test
  void dishThatStaffMadeCheaper_hasItsDiscount() {
    Line cheaper =
        new Line(
            CAKE, CAKES, money("5.00"), money("5.00"), money("1.00"), List.of(new Ordered(NOW, 2)));

    assertThat(best(List.of(bogo(1, 1, "100", null, CAKES, null)), cheaper).total()).isZero();
    assertThat(best(List.of(percent("10", null, category(CAKES))), cheaper).total()).isZero();
    // A percent off everything takes from what is left of it.
    assertThat(best(List.of(percent("10", null, Dishes.ALL)), cheaper).total())
        .isEqualByComparingTo("0.90");
  }

  @Test
  void somethingThatIsNotOnTheMenu_countsForTheWholeOrderOnly() {
    Line custom =
        new Line(
            null, null, money("5.00"), money("5.00"), money("0.00"), List.of(new Ordered(NOW, 2)));

    assertThat(
            best(List.of(running("Any", offer(1, 1, "100", null, Dishes.ALL, null))), custom)
                .total())
        .isZero();
    assertThat(best(List.of(percent("10", null, Dishes.ALL)), custom).total())
        .isEqualByComparingTo("1.00");
  }

  @ParameterizedTest
  @CsvSource({
    "2027-01-04T21:59:59Z, false", // Monday 4:59:59 PM
    "2027-01-04T22:00:00Z, true", // 5 PM
    "2027-01-05T00:59:59Z, true", // 7:59:59 PM
    "2027-01-05T01:00:00Z, false", // 8 PM
    "2027-01-05T22:00:00Z, false", // Tuesday 5 PM
  })
  void happyHour_isOnTheLocationsClock(Instant at, boolean on) {
    Schedule happyHour =
        new Schedule(
            Set.of(DayOfWeek.MONDAY), LocalTime.of(17, 0), LocalTime.of(20, 0), null, null);

    assertThat(at(happyHour, at)).isEqualTo(on);
  }

  @ParameterizedTest
  @CsvSource({
    "2027-01-09T02:59:00Z, false", // Friday 9:59 PM
    "2027-01-09T03:00:00Z, true", // Friday 10 PM
    "2027-01-09T06:59:00Z, true", // Saturday 1:59 AM, still Friday's
    "2027-01-09T07:00:00Z, false", // Saturday 2 AM
    "2027-01-10T04:00:00Z, false", // Saturday 11 PM
    "2027-01-08T06:00:00Z, false", // Friday 1 AM, Thursday's night
  })
  void hoursPastMidnight_belongToTheDayTheyStartOn(Instant at, boolean on) {
    Schedule late =
        new Schedule(Set.of(DayOfWeek.FRIDAY), LocalTime.of(22, 0), LocalTime.of(2, 0), null, null);

    assertThat(at(late, at)).isEqualTo(on);
  }

  @Test
  void dates_countTheFirstAndTheLastDay() {
    LocalDate day = LocalDate.of(2027, 1, 4);

    assertThat(at(new Schedule(Set.of(), null, null, day, day), NOW)).isTrue();
    assertThat(at(new Schedule(Set.of(), null, null, day.plusDays(1), null), NOW)).isFalse();
    assertThat(at(new Schedule(Set.of(), null, null, null, day.minusDays(1)), NOW)).isFalse();
  }

  /** Two cakes ordered in the happy hour and one after it: a pair, and the third is paid. */
  @Test
  void dishes_countByWhenTheyWereOrdered() {
    Instant late = NOW.plusSeconds(4 * 3600);
    Schedule happyHour =
        new Schedule(Set.of(), LocalTime.of(17, 0), LocalTime.of(20, 0), null, null);
    DiscountOffer offer = halfPrice(happyHour);
    Line some =
        new Line(
            CAKE,
            CAKES,
            money("5.00"),
            money("5.00"),
            money("0.00"),
            List.of(new Ordered(NOW, 1), new Ordered(late, 3)));

    assertThat(best(List.of(running("Half price", offer)), some).total())
        .isEqualByComparingTo("2.50");
  }

  @Test
  void offerThatWasChanged_countsForWhatWasOrderedBefore() {
    RunningDiscount before =
        new RunningDiscount(
            UUID.randomUUID(), "Half price", halfPrice(Schedule.ALWAYS), NOW.plusSeconds(1));
    Line early = cake(NOW);
    Line later = cake(NOW.plusSeconds(1));

    assertThat(lines(best(List.of(before), early, later))).containsExactly("2.50", "0.00");
  }

  /** Any sequence of discounts and lines: never more than a line costs, and it adds up. */
  @Test
  void anyOrder_addsUp() {
    Random random = new Random(20270101L);
    for (int i = 0; i < 2000; i++) {
      List<RunningDiscount> discounts = new ArrayList<>();
      for (int d = random.nextInt(8); d >= 0; d--) {
        discounts.add(anyDiscount(random));
      }
      List<Line> order = new ArrayList<>();
      for (int l = random.nextInt(5); l >= 0; l--) {
        boolean cake = random.nextBoolean();
        Money price = new Money(BigDecimal.valueOf(1 + random.nextInt(2000), 2), USD);
        order.add(
            new Line(
                cake ? CAKE : DONUT,
                cake ? CAKES : DONUTS,
                price,
                price,
                money("0.00"),
                List.of(new Ordered(NOW, 1 + random.nextInt(6)))));
      }

      AppliedDiscounts off = AutomaticDiscountRules.best(discounts, order, NEW_YORK);

      if (off.lines().isEmpty()) {
        assertThat(off.total()).isZero();
        continue;
      }
      BigDecimal onLines = BigDecimal.ZERO;
      for (int l = 0; l < order.size(); l++) {
        Line line = order.get(l);
        AppliedDiscounts.LineOff part = off.lines().get(l);
        assertThat(part.amount().isGreaterThan(line.unitPrice().times(line.quantity()))).isFalse();
        assertThat(part.units()).isBetween(0, line.quantity());
        onLines = onLines.add(part.amount().amount());
      }
      assertThat(onLines).isEqualByComparingTo(off.total());
      for (RunningDiscount alone : discounts) {
        assertThat(off.total())
            .isGreaterThanOrEqualTo(
                AutomaticDiscountRules.best(List.of(alone), order, NEW_YORK).total());
      }
    }
  }

  private static RunningDiscount anyDiscount(Random random) {
    UUID bought = random.nextBoolean() ? CAKES : DONUTS;
    return switch (random.nextInt(4)) {
      case 0 ->
          percent(
              String.valueOf(1 + random.nextInt(100)),
              random.nextBoolean() ? "10.00" : null,
              random.nextBoolean() ? Dishes.ALL : category(bought));
      case 1 ->
          amount(
              "%d.37".formatted(random.nextInt(12)),
              random.nextBoolean() ? "10.00" : null,
              random.nextBoolean() ? Dishes.ALL : category(bought));
      case 2 -> freeItem(random.nextBoolean() ? CAKE : DONUT, "5.00");
      default ->
          bogo(
              1 + random.nextInt(3),
              1 + random.nextInt(2),
              String.valueOf(1 + random.nextInt(100)),
              random.nextBoolean() ? 1 : null,
              bought,
              random.nextBoolean() ? CAKES : null);
    };
  }

  private static boolean at(Schedule schedule, Instant at) {
    return best(List.of(running("Half price", halfPrice(schedule))), cake(at)).total().signum() > 0;
  }

  private static AppliedDiscounts best(List<RunningDiscount> discounts, Line... lines) {
    return AutomaticDiscountRules.best(discounts, List.of(lines), NEW_YORK);
  }

  private static List<String> lines(AppliedDiscounts off) {
    return off.lines().stream().map(line -> line.amount().amount().toPlainString()).toList();
  }

  private static Line cake(Instant at) {
    return new Line(
        CAKE, CAKES, money("5.00"), money("5.00"), money("0.00"), List.of(new Ordered(at, 1)));
  }

  private static Line cakes(int quantity) {
    return new Line(
        CAKE,
        CAKES,
        money("5.00"),
        money("5.00"),
        money("0.00"),
        List.of(new Ordered(NOW, quantity)));
  }

  private static Line donuts(int quantity) {
    return new Line(
        DONUT,
        DONUTS,
        money("1.50"),
        money("1.50"),
        money("0.00"),
        List.of(new Ordered(NOW, quantity)));
  }

  private static DiscountOffer halfPrice(Schedule schedule) {
    return new DiscountOffer(
        Type.PERCENT_OFF,
        new BigDecimal("50"),
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        category(CAKES),
        Dishes.ALL,
        schedule,
        LONG_AGO);
  }

  private static RunningDiscount percent(String percent, String spend, Dishes dishes) {
    return running(
        percent + "% off",
        new DiscountOffer(
            Type.PERCENT_OFF,
            new BigDecimal(percent),
            null,
            null,
            spend == null ? null : new BigDecimal(spend),
            null,
            null,
            null,
            null,
            dishes,
            Dishes.ALL,
            Schedule.ALWAYS,
            LONG_AGO));
  }

  private static RunningDiscount amount(String amount, String spend, Dishes dishes) {
    return running(
        amount + " off",
        new DiscountOffer(
            Type.AMOUNT_OFF,
            null,
            new BigDecimal(amount),
            null,
            spend == null ? null : new BigDecimal(spend),
            null,
            null,
            null,
            null,
            dishes,
            Dishes.ALL,
            Schedule.ALWAYS,
            LONG_AGO));
  }

  private static RunningDiscount freeItem(UUID item, String spend) {
    return running(
        "Free item",
        new DiscountOffer(
            Type.FREE_ITEM,
            null,
            null,
            item,
            new BigDecimal(spend),
            null,
            null,
            null,
            null,
            Dishes.ALL,
            Dishes.ALL,
            Schedule.ALWAYS,
            LONG_AGO));
  }

  private static RunningDiscount bogo(
      int buy, int get, String percent, Integer limit, UUID bought, UUID cheaper) {
    return running(
        "Buy %d get %d".formatted(buy, get),
        offer(
            buy,
            get,
            percent,
            limit,
            category(bought),
            cheaper == null ? null : category(cheaper)));
  }

  private static DiscountOffer offer(
      int buy, int get, String percent, Integer limit, Dishes bought, Dishes cheaper) {
    return new DiscountOffer(
        Type.BUY_X_GET_Y,
        new BigDecimal(percent),
        null,
        null,
        null,
        null,
        buy,
        get,
        limit,
        bought,
        cheaper == null ? Dishes.ALL : cheaper,
        Schedule.ALWAYS,
        LONG_AGO);
  }

  private static Dishes category(UUID category) {
    return new Dishes(Set.of(), Set.of(category));
  }

  private static RunningDiscount running(String name, DiscountOffer offer) {
    return new RunningDiscount(UUID.randomUUID(), name, offer, null);
  }

  private static Money money(String amount) {
    return new Money(new BigDecimal(amount), USD);
  }
}
