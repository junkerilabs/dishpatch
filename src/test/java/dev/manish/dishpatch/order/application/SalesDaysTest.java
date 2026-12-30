package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.order.domain.OrderSaved;
import dev.manish.dishpatch.order.domain.SalesFilter;
import dev.manish.dishpatch.order.infrastructure.OrderAnalyticsQueries;
import dev.manish.dishpatch.order.infrastructure.SalesDayQueries;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries;
import dev.manish.dishpatch.order.infrastructure.SalesReportQueries.Window;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;

/** Adding days up, at night and after a change (KAN-186). */
class SalesDaysTest {

  private static final ZoneId NEW_YORK = ReportRanges.DEFAULT_ZONE;
  // 06:00 in New York on March 17.
  private static final Instant NOW = Instant.parse("2027-03-17T10:00:00Z");
  private static final LocalDate YESTERDAY = LocalDate.parse("2027-03-16");

  private final UUID location = UUID.randomUUID();
  private final SalesDayQueries days = mock(SalesDayQueries.class);
  private final SalesReportQueries orders = mock(SalesReportQueries.class);
  private final SchedulerClient scheduler = mock(SchedulerClient.class);

  @Test
  void aDay_isLockedBeforeItsOrdersAreRead() {
    // The clocks went forward on March 14, so that day has 23 hours.
    LocalDate day = LocalDate.parse("2027-03-14");
    Window window =
        new Window(
            List.of(location),
            Instant.parse("2027-03-14T05:00:00Z"),
            Instant.parse("2027-03-15T04:00:00Z"),
            SalesFilter.ALL);

    salesDays(NOW).addUp(location, day);

    InOrder steps = inOrder(days, orders);
    steps.verify(days).lockAsStale(location, NEW_YORK, day);
    steps.verify(orders).cells(window, NEW_YORK);
    steps.verify(orders).items(window);
    steps.verify(days).replace(location, NEW_YORK, day, List.of(), List.of());
  }

  @Test
  void theNightlyRun_addsUpWhatIsMissing_andTheLastWeekAgain() {
    LocalDate first = YESTERDAY.minusDays(9);
    when(days.firstOrders())
        .thenReturn(Map.of(location, first.atTime(12, 0).toInstant(ZoneOffset.UTC)));
    // All but the second day are there.
    when(days.readyDays(List.of(location), NEW_YORK, first, YESTERDAY))
        .thenReturn(
            first
                .datesUntil(YESTERDAY.plusDays(1))
                .filter(day -> !day.equals(first.plusDays(1)))
                .toList());

    salesDays(NOW).repair();

    ArgumentCaptor<LocalDate> added = ArgumentCaptor.forClass(LocalDate.class);
    verify(days, times(8)).replace(any(), any(), added.capture(), any(), any());
    assertThat(added.getAllValues()).first().isEqualTo(first.plusDays(1));
    assertThat(added.getAllValues().subList(1, 8))
        .isEqualTo(YESTERDAY.minusDays(6).datesUntil(YESTERDAY.plusDays(1)).toList());
  }

  @Test
  void theNightlyRun_goesBackAsFarAsReportsCompare_andWaitsAnHourAfterMidnight() {
    Instant justAfterMidnight = Instant.parse("2027-03-17T04:30:00Z");
    LocalDate last = YESTERDAY.minusDays(1);
    when(days.firstOrders()).thenReturn(Map.of(location, Instant.parse("2020-01-01T12:00:00Z")));
    when(days.readyDays(any(), any(), any(), any()))
        .thenAnswer(call ->
            call.<LocalDate>getArgument(2)
                .datesUntil(call.<LocalDate>getArgument(3).plusDays(1))
                .toList());

    salesDays(justAfterMidnight).repair();

    verify(days)
        .readyDays(List.of(location), NEW_YORK, last.minusDays(SalesDays.KEPT_DAYS - 1L), last);
    verify(days, never()).replace(any(), any(), eq(YESTERDAY), any(), any());
  }

  @Test
  void changingAnOrderOfPastDay_makesItStale_andAddsItUpAgain() {
    // 03:00 UTC on March 17 is still March 16 in New York.
    OrderSaved order = new OrderSaved(location, Instant.parse("2027-03-17T03:00:00Z"));

    try (var scope = TenantContext.open(UUID.randomUUID())) {
      changes().onSaved(order);
    }

    verify(days).lockAsStale(location, NEW_YORK, YESTERDAY);
    @SuppressWarnings("unchecked")
    ArgumentCaptor<SchedulableInstance<?>> task =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler).scheduleIfNotExists(task.capture());
    assertThat(task.getValue().getId()).isEqualTo("%s:%s".formatted(location, YESTERDAY));
    assertThat(task.getValue().getNextExecutionTime(NOW)).isEqualTo(NOW);
  }

  @Test
  void todaysOrders_changeNoSummary() {
    changes().onSaved(new OrderSaved(location, Instant.parse("2027-03-17T04:00:00Z")));

    verifyNoInteractions(days, scheduler);
  }

  private SalesDays salesDays(Instant now) {
    return new SalesDays(
        days, orders, ranges(now), mock(PlatformTransactionManager.class), clock(now));
  }

  private SalesDayChanges changes() {
    return new SalesDayChanges(days, ranges(NOW), scheduler, clock(NOW));
  }

  private static ReportRanges ranges(Instant now) {
    // No profile, so the days are New York's.
    return new ReportRanges(
        mock(OrderAnalyticsQueries.class), mock(LocationProfiles.class), clock(now));
  }

  private static Clock clock(Instant now) {
    return Clock.fixed(now, ZoneOffset.UTC);
  }
}
