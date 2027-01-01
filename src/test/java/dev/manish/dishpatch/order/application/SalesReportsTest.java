package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.AccountNames;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.order.application.SalesReports.BestSeller;
import dev.manish.dishpatch.order.application.SalesReports.CurrencyReport;
import dev.manish.dishpatch.order.application.SalesReports.HourSales;
import dev.manish.dishpatch.order.application.SalesReports.SalesReport;
import dev.manish.dishpatch.order.application.SalesReports.Totals;
import dev.manish.dishpatch.order.application.SalesReports.WeekdayHourSales;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.domain.SalesFilter;
import dev.manish.dishpatch.order.infrastructure.OrderAnalyticsQueries;
import dev.manish.dishpatch.order.infrastructure.SalesDayQueries;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.Cell;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.ItemRow;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.Sums;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.TaxRow;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.Window;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SalesReportsTest {

  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
  private static final ZoneId LOS_ANGELES = ZoneId.of("America/Los_Angeles");
  // Wednesday, 15:30 in New York and 12:30 in Los Angeles.
  private static final Instant NOW = Instant.parse("2027-03-17T19:30:00Z");
  private static final LocalDate TODAY = LocalDate.parse("2027-03-17");

  private final UUID east = UUID.randomUUID();
  private final UUID west = UUID.randomUUID();
  private final StaffMember owner = StaffMember.owner(UUID.randomUUID());
  private final OrderAnalyticsQueries analytics = mock(OrderAnalyticsQueries.class);
  private final SalesReportQueries queries = mock(SalesReportQueries.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final AccountNames names = mock(AccountNames.class);
  private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
  private final SalesReports reports =
      new SalesReports(
          new SalesSummaries(mock(SalesDayQueries.class), analytics, queries),
          queries,
          new ReportRanges(analytics, locations, clock),
          names,
          clock);

  @BeforeEach
  void saveLocations() {
    when(analytics.locationsWithOrders(any(), any())).thenReturn(List.of(east, west));
    when(locations.find(east)).thenReturn(Optional.of(profile(east, NEW_YORK)));
    when(locations.find(west)).thenReturn(Optional.of(profile(west, LOS_ANGELES)));
  }

  @Test
  void today_isComparedWithTheSameWeekday_upToTheSameTimeOfDay() {
    SalesReport report =
        reports.report(owner, Optional.of(TODAY), Optional.of(TODAY), Optional.empty());

    assertThat(report.previousFrom()).isEqualTo(TODAY.minusDays(7));
    assertThat(report.previousTo()).isEqualTo(TODAY.minusDays(7));
    verifyWindow(east, NEW_YORK, "2027-03-17T04:00:00Z", "2027-03-17T19:30:00Z");
    verifyWindow(west, LOS_ANGELES, "2027-03-17T07:00:00Z", "2027-03-17T19:30:00Z");
    // The clocks went forward on March 14, so the same time of day is an hour later in UTC.
    verifyWindow(east, NEW_YORK, "2027-03-10T05:00:00Z", "2027-03-10T20:30:00Z");
    verifyWindow(west, LOS_ANGELES, "2027-03-10T08:00:00Z", "2027-03-10T20:30:00Z");
  }

  @Test
  void aRangeThatIsOver_isComparedWithAsManyWholeDaysJustBefore() {
    SalesReport report =
        reports.report(
            owner,
            Optional.of(LocalDate.parse("2027-02-08")),
            Optional.of(LocalDate.parse("2027-02-14")),
            Optional.of(east));

    assertThat(report.previousFrom()).isEqualTo(LocalDate.parse("2027-02-01"));
    assertThat(report.previousTo()).isEqualTo(LocalDate.parse("2027-02-07"));
    verifyWindow(east, NEW_YORK, "2027-02-08T05:00:00Z", "2027-02-15T05:00:00Z");
    verifyWindow(east, NEW_YORK, "2027-02-01T05:00:00Z", "2027-02-08T05:00:00Z");
    assertThat(report.currencies()).isEmpty();
  }

  @Test
  void figuresOfEveryLocation_areAddedUp_andSplit() {
    when(queries.cells(any(), eq(NEW_YORK)))
        .thenReturn(
            List.of(cell(DayOfWeek.WEDNESDAY, 12, PaymentMethod.ONLINE, sums(2, "25.00", "20.00"))))
        .thenReturn(
            List.of(cell(DayOfWeek.WEDNESDAY, 9, PaymentMethod.ONLINE, sums(1, "8.00", "7.00"))));
    when(queries.cells(any(), eq(LOS_ANGELES)))
        .thenReturn(
            List.of(
                cell(
                    DayOfWeek.WEDNESDAY,
                    12,
                    PaymentMethod.CASH_ON_PICKUP,
                    sums(1, "12.00", "10.01")),
                cell(DayOfWeek.TUESDAY, 8, PaymentMethod.ONLINE, Sums.NONE)))
        .thenReturn(List.of());

    // One guest in New York had ordered before.
    when(queries.returningOrders(any(), any()))
        .thenAnswer(call -> {
          Window window = call.getArgument(0);
          return window.locationIds().contains(east) && window.end().equals(NOW)
              ? Map.of("USD", 1)
              : Map.of();
        });

    // Both locations charged tax; only New York did a day earlier too.
    when(queries.tax(any()))
        .thenAnswer(call -> {
          Window window = call.getArgument(0);
          boolean inEast = window.locationIds().contains(east);
          if (!window.end().equals(NOW)) {
            return inEast
                ? Map.of(
                    "USD",
                    new TaxRow(
                        new BigDecimal("0.62"),
                        BigDecimal.ZERO,
                        0,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO))
                : Map.of();
          }
          return Map.of(
              "USD",
              new TaxRow(
                  new BigDecimal(inEast ? "1.78" : "0.80"),
                  new BigDecimal(inEast ? "0.50" : "0.10"),
                  0,
                  new BigDecimal(inEast ? "2.00" : "1.00"),
                  new BigDecimal(inEast ? "1.25" : "0.50"),
                  new BigDecimal(inEast ? "5.00" : "1.25")));
        });

    CurrencyReport usd =
        reports
            .report(owner, Optional.of(TODAY.minusDays(1)), Optional.of(TODAY), Optional.empty())
            .currencies()
            .getFirst();

    assertThat(usd.totals())
        .isEqualTo(
            new Totals(
                3,
                new BigDecimal("37.00"),
                new BigDecimal("30.01"),
                new BigDecimal("2.58"),
                new BigDecimal("0.60"),
                new BigDecimal("6.25"),
                new BigDecimal("3.00"),
                new BigDecimal("1.75"),
                new BigDecimal("10.00"),
                1,
                2,
                3,
                3,
                new BigDecimal("3.00"),
                new BigDecimal("1.50"),
                Optional.of(13)));
    assertThat(usd.previous().orders()).isEqualTo(1);
    assertThat(usd.previous().tax()).isEqualByComparingTo("0.62");
    assertThat(usd.byHour()).hasSize(24);
    assertThat(usd.byHour().get(12)).extracting(HourSales::sales).extracting("orders").isEqualTo(3);
    assertThat(usd.byWeekday()).extracting("days").containsExactly(0, 1, 1, 0, 0, 0, 0);
    assertThat(usd.byWeekdayAndHour())
        .extracting(WeekdayHourSales::weekday, WeekdayHourSales::hour)
        .containsExactly(tuple(DayOfWeek.WEDNESDAY, 12));
    assertThat(usd.byPaymentMethod()).extracting("sales.orders").containsExactly(2, 1, 0);
    assertThat(usd.byFulfillment().getFirst().sales().averageOrder()).isEqualByComparingTo("10.00");
    assertThat(usd.byFulfillment())
        .extracting("fulfillment")
        .containsExactly(Fulfillment.PICKUP, Fulfillment.DELIVERY);
    assertThat(usd.byChannel()).extracting("channel").containsExactly(OrderChannel.WEBSITE);
  }

  @Test
  void ordersToEatIn_andThoseOfTill_haveTheirOwnRow_onceThereAreAny() {
    when(queries.cells(any(), any()))
        .thenReturn(
            List.of(
                cell(DayOfWeek.WEDNESDAY, 12, PaymentMethod.ONLINE, sums(1, "10.00", "9.00")),
                new Cell(
                    "USD",
                    DayOfWeek.WEDNESDAY,
                    12,
                    Fulfillment.FOR_HERE,
                    PaymentMethod.CASH_AT_TILL,
                    OrderChannel.TILL,
                    sums(2, "30.00", "27.00"))))
        .thenReturn(List.of());
    // One of the two at the till left no name.
    when(queries.tax(any()))
        .thenReturn(
            Map.of(
                "USD",
                new TaxRow(
                    new BigDecimal("3.12"),
                    BigDecimal.ZERO,
                    1,
                    BigDecimal.ZERO,
                    BigDecimal.ZERO,
                    BigDecimal.ZERO)))
        .thenReturn(Map.of());

    CurrencyReport usd =
        reports
            .report(owner, Optional.of(TODAY), Optional.of(TODAY), Optional.empty())
            .currencies()
            .getFirst();

    assertThat(usd.byFulfillment())
        .extracting("fulfillment", "sales.orders")
        .containsExactly(
            tuple(Fulfillment.PICKUP, 1),
            tuple(Fulfillment.DELIVERY, 0),
            tuple(Fulfillment.FOR_HERE, 2));
    assertThat(usd.byChannel())
        .extracting("channel", "sales.orders", "sales.refunded")
        .containsExactly(
            tuple(OrderChannel.WEBSITE, 1, new BigDecimal("0.50")),
            tuple(OrderChannel.TILL, 2, new BigDecimal("1.00")));
    assertThat(usd.byPaymentMethod())
        .extracting("paymentMethod", "sales.orders")
        .contains(tuple(PaymentMethod.CASH_AT_TILL, 2));
    assertThat(usd.totals().newGuests()).isEqualTo(2);
  }

  @Test
  void bestSellers_areOnePerItem_underItsNewestName_byQuantityAndBySales() {
    UUID burger = UUID.randomUUID();
    UUID steak = UUID.randomUUID();
    when(queries.cells(any(), any()))
        .thenReturn(
            List.of(
                cell(DayOfWeek.WEDNESDAY, 12, PaymentMethod.ONLINE, sums(9, "90.00", "80.00"))));
    List<ItemRow> many =
        IntStream.range(0, 10)
            .mapToObj(n -> item(UUID.randomUUID(), "Side", 1, 1, "1.00"))
            .toList();
    when(queries.items(any()))
        .thenReturn(
            Stream.concat(
                    many.stream(),
                    Stream.of(
                        item(burger, "House burger", 5, 2, "10.00"),
                        item(burger, "Burger", 1, 4, "20.00"),
                        item(steak, "Steak", 3, 2, "40.00")))
                .toList());

    CurrencyReport usd =
        reports
            .report(owner, Optional.of(TODAY), Optional.of(TODAY), Optional.of(east))
            .currencies()
            .getFirst();

    assertThat(usd.topByQuantity()).hasSize(SalesReports.BEST_SELLERS);
    assertThat(usd.topByQuantity().getFirst())
        .isEqualTo(
            new BestSeller(
                burger, "House burger", 6, new BigDecimal("30.00"), new BigDecimal("0.3750")));
    assertThat(usd.topBySales().getFirst().name()).isEqualTo("Steak");
  }

  @Test
  void aPeriodWithNoSales_hasNoAverages() {
    when(queries.cells(any(), any()))
        .thenReturn(List.of(cell(DayOfWeek.MONDAY, 9, PaymentMethod.ONLINE, Sums.NONE)));
    when(queries.items(any())).thenReturn(List.of(item(east, "Free soda", 1, 1, "0.00")));

    CurrencyReport usd =
        reports
            .report(owner, Optional.empty(), Optional.empty(), Optional.of(east))
            .currencies()
            .getFirst();

    assertThat(usd.totals().averageOrder()).isZero();
    assertThat(usd.totals().averageMinutesToReady()).isEmpty();
    assertThat(usd.topBySales().getFirst().shareOfSales()).isZero();
  }

  @Test
  void aManagerWithoutLocations_getsNothing() {
    SalesReport report =
        reports.report(
            StaffMember.at(UUID.randomUUID(), Set.of()),
            Optional.empty(),
            Optional.empty(),
            Optional.empty());

    assertThat(report.currencies()).isEmpty();
    verifyNoInteractions(queries);
  }

  @Test
  void aGuestOfAnotherLocation_isNotNew_whenOneLocationIsAskedFor() {
    reports.report(owner, Optional.of(TODAY), Optional.of(TODAY), Optional.of(east));

    verify(queries, times(2)).returningOrders(any(), eq(Set.of(east, west)));
  }

  private void verifyWindow(UUID location, ZoneId zone, String start, String end) {
    verify(queries)
        .cells(
            eq(
                new Window(
                    List.of(location), Instant.parse(start), Instant.parse(end), SalesFilter.ALL)),
            eq(zone));
  }

  private static Cell cell(DayOfWeek weekday, int hour, PaymentMethod method, Sums sums) {
    return new Cell("USD", weekday, hour, Fulfillment.PICKUP, method, OrderChannel.WEBSITE, sums);
  }

  private static Sums sums(int orders, String sales, String food) {
    return new Sums(
        orders,
        new BigDecimal(sales),
        new BigDecimal(food),
        BigDecimal.ZERO,
        BigDecimal.ZERO,
        orders,
        orders,
        new BigDecimal(orders).setScale(2),
        new BigDecimal(orders).multiply(new BigDecimal("0.50")),
        0,
        BigDecimal.ZERO,
        orders,
        new BigDecimal(orders).multiply(new BigDecimal("756")));
  }

  private static ItemRow item(UUID id, String name, int day, int sold, String sales) {
    return new ItemRow(
        "USD", id, name, NOW.minus(Duration.ofDays(9L - day)), sold, new BigDecimal(sales));
  }

  private static LocationProfile profile(UUID id, ZoneId zone) {
    return new LocationProfile(
        id,
        "Harbor",
        new LocationProfiles.Address("1 Pier", "", "Los Angeles", "CA", "90001", "US"),
        "+13105550123",
        zone,
        Currency.getInstance("USD"),
        true);
  }
}
