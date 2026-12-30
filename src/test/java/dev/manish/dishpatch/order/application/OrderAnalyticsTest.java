package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.application.OrderAnalytics.LocationDay;
import dev.manish.dishpatch.order.domain.SalesFilter;
import dev.manish.dishpatch.order.infrastructure.OrderAnalyticsQueries;
import dev.manish.dishpatch.order.infrastructure.OrderAnalyticsQueries.DayRow;
import dev.manish.dishpatch.order.infrastructure.SalesDayQueries;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderAnalyticsTest {

  private static final LocalDate MARCH_1 = LocalDate.parse("2027-03-01");
  private static final LocalDate MARCH_2 = LocalDate.parse("2027-03-02");
  private static final ZoneId LOS_ANGELES = ZoneId.of("America/Los_Angeles");

  private final UUID east = UUID.randomUUID();
  private final UUID west = UUID.randomUUID();
  private final OrderAnalyticsQueries queries = mock(OrderAnalyticsQueries.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  // 03:00 UTC on March 2 is still March 1 in New York.
  private final OrderAnalytics analytics =
      new OrderAnalytics(
          new SalesSummaries(mock(SalesDayQueries.class), queries, mock(SalesReportQueries.class)),
          new ReportRanges(
              queries,
              locations,
              Clock.fixed(Instant.parse("2027-03-02T03:00:00Z"), ZoneOffset.UTC)));

  @Test
  void owner_seesEveryLocationWithOrders_eachInItsOwnZone_byDayThenLocation() {
    when(queries.locationsWithOrders(any(), any())).thenReturn(List.of(east, west));
    when(locations.find(west)).thenReturn(Optional.of(profile(west, LOS_ANGELES)));
    when(locations.find(east)).thenReturn(Optional.empty());
    when(queries.daily(east, ReportRanges.DEFAULT_ZONE, MARCH_1, MARCH_2, SalesFilter.ALL))
        .thenReturn(List.of(row(MARCH_2, Fulfillment.PICKUP), row(MARCH_1, Fulfillment.DELIVERY)));
    when(queries.daily(west, LOS_ANGELES, MARCH_1, MARCH_2, SalesFilter.ALL))
        .thenReturn(List.of(row(MARCH_1, Fulfillment.PICKUP)));

    List<LocationDay> days =
        analytics.daily(
            StaffMember.owner(UUID.randomUUID()),
            Optional.of(MARCH_1),
            Optional.of(MARCH_2),
            Optional.empty(),
            SalesFilter.ALL);

    assertThat(days).extracting(LocationDay::day).containsExactly(MARCH_1, MARCH_1, MARCH_2);
    assertThat(days.get(2).locationId()).isEqualTo(east);
    assertThat(days.get(0).sales()).isEqualByComparingTo("20.00");
    assertThat(days.get(0).foodSales()).isEqualByComparingTo("18.00");
    verify(queries)
        .locationsWithOrders(
            Instant.parse("2027-02-28T00:00:00Z"), Instant.parse("2027-03-04T00:00:00Z"));
  }

  @Test
  void manager_seesOnlyTheirLocations_andIsRefusedAnother() {
    StaffMember manager = StaffMember.at(UUID.randomUUID(), Set.of(west));
    when(locations.find(west)).thenReturn(Optional.of(profile(west, LOS_ANGELES)));

    analytics.daily(
        manager, Optional.of(MARCH_1), Optional.of(MARCH_1), Optional.empty(), SalesFilter.ALL);

    verify(queries).daily(west, LOS_ANGELES, MARCH_1, MARCH_1, SalesFilter.ALL);
    verify(queries, never()).locationsWithOrders(any(), any());
    assertThatThrownBy(() ->
            analytics.daily(
                manager,
                Optional.of(MARCH_1),
                Optional.of(MARCH_1),
                Optional.of(east),
                SalesFilter.ALL))
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(LocationScopeErrorCode.LOCATION_NOT_ASSIGNED);
  }

  @Test
  void defaultRange_endsOnTheLatestTodayAmongTheLocations() {
    ZoneId tokyo = ZoneId.of("Asia/Tokyo");
    // 03:00 UTC on March 2 is March 2 in Tokyo, while New York and Los Angeles are on March 1.
    when(queries.locationsWithOrders(any(), any())).thenReturn(List.of(east, west));
    when(locations.find(east)).thenReturn(Optional.of(profile(east, tokyo)));
    when(locations.find(west)).thenReturn(Optional.of(profile(west, LOS_ANGELES)));

    analytics.daily(
        StaffMember.owner(UUID.randomUUID()),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        SalesFilter.ALL);

    verify(queries).daily(east, tokyo, LocalDate.parse("2027-02-01"), MARCH_2, SalesFilter.ALL);
    verify(queries)
        .daily(west, LOS_ANGELES, LocalDate.parse("2027-02-01"), MARCH_2, SalesFilter.ALL);
    // The candidates are read over a window that holds every zone's today.
    verify(queries)
        .locationsWithOrders(
            Instant.parse("2027-01-30T00:00:00Z"), Instant.parse("2027-03-04T00:00:00Z"));
  }

  @Test
  void ownerWithNoOrdersYet_getsNothing() {
    assertThat(
            analytics.daily(
                StaffMember.owner(UUID.randomUUID()),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                SalesFilter.ALL))
        .isEmpty();
    verify(queries, never()).daily(any(), any(), any(), any(), any());
  }

  @Test
  void rangeDefaultsToThirtyDaysUpToTodayInNewYork_andIsCheckedForOrderAndLength() {
    StaffMember owner = StaffMember.owner(UUID.randomUUID());
    when(locations.find(east)).thenReturn(Optional.empty());

    analytics.daily(owner, Optional.empty(), Optional.empty(), Optional.of(east), SalesFilter.ALL);

    verify(queries)
        .daily(
            east,
            ReportRanges.DEFAULT_ZONE,
            LocalDate.parse("2027-01-31"),
            MARCH_1,
            SalesFilter.ALL);
    assertThat(
            analytics.daily(
                owner,
                Optional.of(MARCH_1),
                Optional.of(MARCH_1.plusDays(365)),
                Optional.of(east),
                SalesFilter.ALL))
        .isEmpty();
    for (LocalDate[] range :
        new LocalDate[][] {{MARCH_2, MARCH_1}, {MARCH_1, MARCH_1.plusDays(366)}}) {
      assertThatThrownBy(() ->
              analytics.daily(
                  owner,
                  Optional.of(range[0]),
                  Optional.of(range[1]),
                  Optional.empty(),
                  SalesFilter.ALL))
          .isInstanceOf(DomainException.class)
          .extracting(e -> ((DomainException) e).code())
          .isEqualTo(OrderErrorCode.REPORT_RANGE_INVALID);
    }
  }

  private static DayRow row(LocalDate day, Fulfillment fulfillment) {
    return new DayRow(
        day,
        fulfillment,
        "USD",
        2,
        new BigDecimal("20.00"),
        new BigDecimal("18.00"),
        1,
        new BigDecimal("5.00"),
        new BigDecimal("1.00"),
        0,
        BigDecimal.ZERO);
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
