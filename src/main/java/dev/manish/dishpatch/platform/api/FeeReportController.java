package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.FeeReports;
import dev.manish.dishpatch.platform.domain.OrderFeeMonth;
import dev.manish.dishpatch.platform.domain.OrderFeeMonth.Volume;
import dev.manish.dishpatch.platform.domain.ProcessingFeeDay;
import dev.manish.dishpatch.platform.domain.ReportedLocation;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Optional;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Fee reports across restaurants for the console: Stripe's fees against the estimate (KAN-235) and
 * orders without a Dishpatch fee (KAN-236). Every operator may read them.
 */
@RestController
@RequestMapping(FeeReportController.PATH)
@PreAuthorize("hasRole('OPERATOR')")
@ApiResponse(responseCode = "200", description = "OK")
@ApiResponse(
    responseCode = "400",
    description = "The range ends before it starts or is longer than 366 days",
    content =
        @Content(
            mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
            schema = @Schema(implementation = ProblemSchema.class)))
public class FeeReportController {

  static final String PATH = "/api/v1/platform/reports";

  private final FeeReports reports;

  /**
   * Creates the controller.
   *
   * @param reports sums the orders
   */
  FeeReportController(FeeReports reports) {
    this.reports = reports;
  }

  /**
   * Stripe's fees against the estimate, per location and day.
   *
   * @param from the first day
   * @param to the last day
   * @param tenantId only this restaurant
   * @param locationId only this location
   * @param pageable the page number and size; any sort is ignored
   * @return one page, newest day first
   */
  @GetMapping("/processing-fees")
  @Operation(
      operationId = "listProcessingFeeDays",
      summary = "Compare Stripe's fees with the estimate, by location and day",
      description =
          "Days are in each location's own time zone. The three amounts cover the orders whose"
              + " actual fee has arrived; waitingOrders counts the rest.")
  public PagedModel<ProcessingFeeDayResponse> listProcessingFeeDays(
      @Parameter(description = "The first day; 30 days up to the last if left out")
          @RequestParam(required = false)
          @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate from,
      @Parameter(description = "The last day, at most 366 days after the first; today if left out")
          @RequestParam(required = false)
          @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate to,
      @Parameter(description = "Only this restaurant") @RequestParam(required = false)
          UUID tenantId,
      @Parameter(description = "Only this location") @RequestParam(required = false)
          UUID locationId,
      @ParameterObject @PageableDefault(size = 50) Pageable pageable) {
    return new PagedModel<>(
        reports
            .processingFees(
                Optional.ofNullable(from),
                Optional.ofNullable(to),
                Optional.ofNullable(tenantId),
                Optional.ofNullable(locationId),
                pageable)
            .map(ProcessingFeeDayResponse::of));
  }

  /**
   * Orders with and without a Dishpatch fee, per location and month.
   *
   * @param from the first month
   * @param to the last month
   * @param tenantId only this restaurant
   * @param locationId only this location
   * @param pageable the page number and size; any sort is ignored
   * @return one page, newest month first
   */
  @GetMapping("/order-fees")
  @Operation(
      operationId = "listOrderFeeMonths",
      summary = "Count orders with and without the service fee, by location and month",
      description =
          "Months are in each location's own time zone. Cancelled orders and card orders that were"
              + " never paid are left out.")
  public PagedModel<OrderFeeMonthResponse> listOrderFeeMonths(
      @Parameter(
              description = "The first month; 12 months up to the last if left out",
              schema = @Schema(type = "string", example = "2026-12"))
          @RequestParam(required = false)
          YearMonth from,
      @Parameter(
              description = "The last month, at most 12 months in all; this month if left out",
              schema = @Schema(type = "string", example = "2026-12"))
          @RequestParam(required = false)
          YearMonth to,
      @Parameter(description = "Only this restaurant") @RequestParam(required = false)
          UUID tenantId,
      @Parameter(description = "Only this location") @RequestParam(required = false)
          UUID locationId,
      @ParameterObject @PageableDefault(size = 50) Pageable pageable) {
    return new PagedModel<>(
        reports
            .orderFees(
                Optional.ofNullable(from),
                Optional.ofNullable(to),
                Optional.ofNullable(tenantId),
                Optional.ofNullable(locationId),
                pageable)
            .map(OrderFeeMonthResponse::of));
  }

  /**
   * Stripe's fees for one location's card payments of one day.
   *
   * @param tenantId the restaurant
   * @param tenantName its name
   * @param locationId the location
   * @param locationName its name
   * @param day the day in the location's time zone
   * @param currency the amounts' currency
   * @param orders orders paid by card
   * @param waitingOrders how many of them still wait for their actual fee
   * @param estimatedFee what the orders with an actual fee estimated
   * @param actualFee what Stripe charged
   * @param difference the actual fee less the estimate; positive when Stripe charged more
   */
  public record ProcessingFeeDayResponse(
      UUID tenantId,
      String tenantName,
      UUID locationId,
      String locationName,
      LocalDate day,
      String currency,
      long orders,
      long waitingOrders,
      BigDecimal estimatedFee,
      BigDecimal actualFee,
      BigDecimal difference) {

    static ProcessingFeeDayResponse of(ProcessingFeeDay day) {
      ReportedLocation location = day.location();
      return new ProcessingFeeDayResponse(
          location.tenantId(),
          location.tenantName(),
          location.locationId(),
          location.locationName(),
          day.day(),
          day.currency(),
          day.orders(),
          day.waitingOrders(),
          day.estimatedFee(),
          day.actualFee(),
          day.difference());
    }
  }

  /**
   * One location's orders of one month, by whether they carried a Dishpatch fee.
   *
   * @param tenantId the restaurant
   * @param tenantName its name
   * @param locationId the location
   * @param locationName its name
   * @param month the month in the location's time zone
   * @param currency the amounts' currency
   * @param cash orders paid in person
   * @param zeroTotal online orders with nothing left to pay
   * @param waived card orders whose fee a monthly plan turned off
   * @param cardWithFee card orders with a Dishpatch fee
   * @param cardWithoutFee card orders with no fee for another reason, such as a tier of zero
   * @param dishpatchFees the Dishpatch fees of those with one, before anything was returned
   */
  public record OrderFeeMonthResponse(
      UUID tenantId,
      String tenantName,
      UUID locationId,
      String locationName,
      @Schema(type = "string", example = "2026-12") String month,
      String currency,
      OrderVolumeResponse cash,
      OrderVolumeResponse zeroTotal,
      OrderVolumeResponse waived,
      OrderVolumeResponse cardWithFee,
      OrderVolumeResponse cardWithoutFee,
      BigDecimal dishpatchFees) {

    static OrderFeeMonthResponse of(OrderFeeMonth month) {
      ReportedLocation location = month.location();
      return new OrderFeeMonthResponse(
          location.tenantId(),
          location.tenantName(),
          location.locationId(),
          location.locationName(),
          month.month().toString(),
          month.currency(),
          OrderVolumeResponse.of(month.cash()),
          OrderVolumeResponse.of(month.zeroTotal()),
          OrderVolumeResponse.of(month.waived()),
          OrderVolumeResponse.of(month.cardWithFee()),
          OrderVolumeResponse.of(month.cardWithoutFee()),
          month.dishpatchFees());
    }
  }

  /**
   * Some orders and what they came to.
   *
   * @param orders how many
   * @param total their totals, before refunds
   */
  public record OrderVolumeResponse(long orders, BigDecimal total) {

    static OrderVolumeResponse of(Volume volume) {
      return new OrderVolumeResponse(volume.orders(), volume.total());
    }
  }
}
