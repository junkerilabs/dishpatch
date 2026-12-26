package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.domain.FeeReportFilter;
import dev.manish.dishpatch.platform.domain.OrderFeeMonth;
import dev.manish.dishpatch.platform.domain.ProcessingFeeDay;
import dev.manish.dishpatch.platform.infrastructure.FeeReportRows;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The operators' fee reports across restaurants: how far Stripe's fees are from the estimate
 * (KAN-235), and which orders carry no Dishpatch fee (KAN-236).
 */
@Service
public class FeeReports {

  /** The longest range one report covers. */
  static final int MAX_DAYS = 366;

  private static final int DEFAULT_DAYS = 30;
  private static final int DEFAULT_MONTHS = 12;

  private final FeeReportRows rows;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param rows sums the orders
   * @param clock decides today, when the caller gives no end
   */
  public FeeReports(FeeReportRows rows, Clock clock) {
    this.rows = rows;
    this.clock = clock;
  }

  /**
   * Estimated and actual processing fees per location and day.
   *
   * @param from the first day, or empty for {@value #DEFAULT_DAYS} days up to the last
   * @param to the last day, or empty for today
   * @param tenantId only this restaurant, or empty for all
   * @param locationId only this location, or empty for all
   * @param pageable the page
   * @return one page, newest day first
   * @throws DomainException with {@link PlatformErrorCode#VALIDATION_FAILED} for a range that ends
   *     before it starts or is longer than {@value #MAX_DAYS} days
   */
  @Transactional(readOnly = true)
  public Page<ProcessingFeeDay> processingFees(
      Optional<LocalDate> from,
      Optional<LocalDate> to,
      Optional<UUID> tenantId,
      Optional<UUID> locationId,
      Pageable pageable) {
    LocalDate last = to.orElseGet(this::today);
    LocalDate first = from.orElse(last.minusDays(DEFAULT_DAYS - 1L));
    return rows.processingFees(filter(first, last, tenantId, locationId), pageable);
  }

  /**
   * Orders with and without a Dishpatch fee per location and month.
   *
   * @param from the first month, or empty for {@value #DEFAULT_MONTHS} months up to the last
   * @param to the last month, or empty for this one
   * @param tenantId only this restaurant, or empty for all
   * @param locationId only this location, or empty for all
   * @param pageable the page
   * @return one page, newest month first
   * @throws DomainException with {@link PlatformErrorCode#VALIDATION_FAILED} for a range that ends
   *     before it starts or is longer than {@value #MAX_DAYS} days
   */
  @Transactional(readOnly = true)
  public Page<OrderFeeMonth> orderFees(
      Optional<YearMonth> from,
      Optional<YearMonth> to,
      Optional<UUID> tenantId,
      Optional<UUID> locationId,
      Pageable pageable) {
    YearMonth last = to.orElseGet(() -> YearMonth.from(today()));
    YearMonth first = from.orElse(last.minusMonths(DEFAULT_MONTHS - 1L));
    return rows.orderFees(
        filter(first.atDay(1), last.atEndOfMonth(), tenantId, locationId), pageable);
  }

  private LocalDate today() {
    return LocalDate.now(clock.withZone(ZoneOffset.UTC));
  }

  private static FeeReportFilter filter(
      LocalDate from, LocalDate to, Optional<UUID> tenantId, Optional<UUID> locationId) {
    if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED,
          "The range must end on or after its start and cover at most %d days".formatted(MAX_DAYS));
    }
    return new FeeReportFilter(from, to, tenantId, locationId);
  }
}
