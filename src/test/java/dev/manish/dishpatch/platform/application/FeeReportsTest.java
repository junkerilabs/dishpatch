package dev.manish.dishpatch.platform.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.platform.domain.FeeReportFilter;
import dev.manish.dishpatch.platform.infrastructure.FeeReportRows;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

class FeeReportsTest {

  private static final Pageable PAGE = PageRequest.of(0, 50);

  private final FeeReportRows rows = mock(FeeReportRows.class);
  private final FeeReports reports =
      new FeeReports(rows, Clock.fixed(Instant.parse("2026-12-26T12:00:00Z"), ZoneOffset.UTC));

  @Test
  void processingFees_withoutRange_coverThirtyDaysUpToToday() {
    UUID tenant = UUID.randomUUID();
    UUID location = UUID.randomUUID();

    reports.processingFees(
        Optional.empty(), Optional.empty(), Optional.of(tenant), Optional.of(location), PAGE);

    verify(rows)
        .processingFees(
            new FeeReportFilter(
                LocalDate.of(2026, 11, 27),
                LocalDate.of(2026, 12, 26),
                Optional.of(tenant),
                Optional.of(location)),
            PAGE);
  }

  @Test
  void orderFees_withoutRange_coverTwelveWholeMonths() {
    reports.orderFees(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), PAGE);

    verify(rows)
        .orderFees(
            new FeeReportFilter(
                LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 12, 31),
                Optional.empty(),
                Optional.empty()),
            PAGE);
  }

  @Test
  void rangesThatEndBeforeTheyStart_orAreTooLong_areRefused() {
    LocalDate day = LocalDate.of(2026, 12, 1);
    refused(() ->
        reports.processingFees(
            Optional.of(day),
            Optional.of(day.minusDays(1)),
            Optional.empty(),
            Optional.empty(),
            PAGE));
    refused(() ->
        reports.processingFees(
            Optional.of(day),
            Optional.of(day.plusDays(FeeReports.MAX_DAYS)),
            Optional.empty(),
            Optional.empty(),
            PAGE));
    YearMonth month = YearMonth.of(2025, 12);
    refused(() ->
        reports.orderFees(
            Optional.of(month),
            Optional.of(month.plusMonths(12)),
            Optional.empty(),
            Optional.empty(),
            PAGE));

    verifyNoInteractions(rows);
  }

  private static void refused(Runnable report) {
    assertThatThrownBy(report::run)
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.VALIDATION_FAILED));
  }
}
