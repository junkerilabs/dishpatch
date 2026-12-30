package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.domain.SalesFilter;
import dev.manish.dishpatch.order.infrastructure.OrderAnalyticsQueries;
import dev.manish.dishpatch.order.infrastructure.SalesDayQueries;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.ItemRow;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.Window;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Which days come from the summaries and which from the orders (KAN-186). */
class SalesSummariesTest {

  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
  private static final LocalDate MARCH_1 = LocalDate.parse("2027-03-01");

  private final UUID location = UUID.randomUUID();
  private final List<UUID> here = List.of(location);
  private final SalesDayQueries days = mock(SalesDayQueries.class);
  private final OrderAnalyticsQueries daily = mock(OrderAnalyticsQueries.class);
  private final SalesReportQueries orders = mock(SalesReportQueries.class);
  private final SalesSummaries summaries = new SalesSummaries(days, daily, orders);

  @Test
  void daily_readsTheOrdersOnlyForTheStretchesInBetween() {
    List<LocalDate> ready = List.of(day(2), day(3), day(6));
    when(days.readyDays(here, NEW_YORK, day(1), day(8))).thenReturn(ready);

    summaries.daily(location, NEW_YORK, day(1), day(8), SalesFilter.ALL);

    verify(days).daily(location, ready, SalesFilter.ALL);
    verify(daily).daily(location, NEW_YORK, day(1), day(1), SalesFilter.ALL);
    verify(daily).daily(location, NEW_YORK, day(4), day(5), SalesFilter.ALL);
    verify(daily).daily(location, NEW_YORK, day(7), day(8), SalesFilter.ALL);
    verifyNoMoreInteractions(daily);
  }

  @Test
  void aRangeWithEverySummary_readsNoOrders() {
    List<LocalDate> ready = List.of(day(1), day(2));
    Window window = window("2027-03-01T05:00:00Z", "2027-03-03T05:00:00Z");
    when(days.readyDays(here, NEW_YORK, day(1), day(2))).thenReturn(ready);

    summaries.cells(window, NEW_YORK);

    verify(days).cells(here, ready, SalesFilter.ALL);
    verifyNoInteractions(orders);
  }

  @Test
  void theDayThatIsNotOver_comesFromTheOrders_upToTheWindowsEnd() {
    ItemRow stored = item(3);
    ItemRow live = item(1);
    Window window = window("2027-03-01T05:00:00Z", "2027-03-02T20:30:00Z");
    when(days.readyDays(here, NEW_YORK, day(1), day(1))).thenReturn(List.of(day(1)));
    when(days.items(here, List.of(day(1)))).thenReturn(List.of(stored));
    when(orders.items(window("2027-03-02T05:00:00Z", "2027-03-02T20:30:00Z")))
        .thenReturn(List.of(live));

    assertThat(summaries.items(window, NEW_YORK)).containsExactly(stored, live);
  }

  @Test
  void withoutSummaries_theWholeWindowIsReadAtOnce() {
    Window window = window("2027-03-01T05:00:00Z", "2027-03-20T19:30:00Z");

    summaries.cells(window, NEW_YORK);

    verify(orders).cells(window, NEW_YORK);
    verify(days, never()).cells(any(), any(), any());
  }

  /** The summaries keep the items of all orders together, but the hours split (KAN-379). */
  @Test
  void someOrders_haveTheirHoursFromTheSummaries_andTheirItemsFromTheOrders() {
    SalesFilter cash = SalesFilter.of(null, Set.of(PaymentMethod.CASH_AT_TILL));
    Window window =
        new Window(
            here,
            Instant.parse("2027-03-01T05:00:00Z"),
            Instant.parse("2027-03-03T05:00:00Z"),
            cash);
    List<LocalDate> ready = List.of(day(1), day(2));
    when(days.readyDays(here, NEW_YORK, day(1), day(2))).thenReturn(ready);

    summaries.cells(window, NEW_YORK);
    summaries.items(window, NEW_YORK);

    verify(days).cells(here, ready, cash);
    verify(orders).items(window);
    verifyNoMoreInteractions(orders);
  }

  private Window window(String start, String end) {
    return new Window(here, Instant.parse(start), Instant.parse(end), SalesFilter.ALL);
  }

  private static LocalDate day(int number) {
    return MARCH_1.withDayOfMonth(number);
  }

  private static ItemRow item(int sold) {
    return new ItemRow(
        "USD", UUID.randomUUID(), "Cola", Instant.EPOCH, sold, new BigDecimal("2.50"));
  }
}
