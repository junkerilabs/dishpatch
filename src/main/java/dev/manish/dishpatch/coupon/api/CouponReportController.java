package dev.manish.dishpatch.coupon.api;

import dev.manish.dishpatch.coupon.application.CouponReports;
import dev.manish.dishpatch.coupon.domain.CouponRedemption;
import dev.manish.dishpatch.coupon.domain.CouponStats;
import dev.manish.dishpatch.coupon.domain.RedemptionStatus;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.web.CsvExport;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Window;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/** How each coupon performs, for owners (KAN-211): counts, the uses page by page and a CSV. */
@RestController
@RequestMapping(CouponReportController.PATH)
@PreAuthorize("hasRole('OWNER')")
public class CouponReportController {

  /** Where one coupon's reports live. */
  static final String PATH = "/api/v1/coupons/{couponId}";

  private static final List<String> EXPORT_HEADER =
      List.of("usedAt", "orderId", "customerId", "status", "discount", "currency");

  private final CouponReports reports;

  /**
   * Creates the controller.
   *
   * @param reports reads coupon reports
   */
  public CouponReportController(CouponReports reports) {
    this.reports = reports;
  }

  /**
   * Counts a coupon's uses and adds up the discount paid orders kept.
   *
   * @param couponId the coupon
   * @return the stats
   */
  @GetMapping("/stats")
  @Operation(operationId = "getCouponStats", summary = "Count a coupon's uses and discounts")
  public StatsResponse stats(@PathVariable UUID couponId) {
    return StatsResponse.from(reports.stats(couponId));
  }

  /**
   * Pages a coupon's uses, newest first, by cursor.
   *
   * @param couponId the coupon
   * @param cursor the {@code next} cursor of the last page; none for the first page
   * @param size the most uses on the page
   * @return one page of uses and the cursor of the next, if there is one
   */
  @GetMapping("/uses")
  @Operation(operationId = "listCouponUses", summary = "Page a coupon's uses, newest first")
  public UsePage uses(
      @PathVariable UUID couponId,
      @Parameter(description = "The next cursor of the last page; leave out for the first page")
          @RequestParam(required = false)
          String cursor,
      @Parameter(description = "The most uses on the page")
          @RequestParam(defaultValue = "50")
          @Min(1) @Max(100) int size) {
    Window<CouponRedemption> page = reports.uses(couponId, UseCursor.decode(cursor), size);
    String next =
        page.hasNext() && !page.isEmpty()
            ? UseCursor.encode(page.positionAt(page.size() - 1))
            : null;
    return new UsePage(page.getContent().stream().map(UseResponse::from).toList(), next);
  }

  /**
   * Downloads a coupon's newest uses as a CSV file, at most {@value CouponReports#EXPORT_LIMIT}.
   *
   * @param couponId the coupon
   * @return the file, streamed
   */
  @GetMapping("/uses/export")
  @Operation(
      operationId = "exportCouponUses",
      summary = "Download a coupon's newest uses as CSV, at most 10000")
  @ApiResponse(
      responseCode = "200",
      description = "The CSV file",
      content =
          @Content(
              mediaType = CsvExport.TEXT_CSV,
              schema = @Schema(type = "string", format = "binary")))
  public ResponseEntity<StreamingResponseBody> export(@PathVariable UUID couponId) {
    // Read and audited here, in the request's transaction; the file is written afterwards.
    List<CouponRedemption> uses = reports.export(couponId);
    return CsvExport.response(
        "coupon-%s-uses.csv".formatted(couponId),
        CouponReports.EXPORT_LIMIT,
        EXPORT_HEADER,
        table ->
            uses.forEach(use ->
                table.add(
                    use.getCreatedAt(),
                    use.getOrderId(),
                    use.getCustomerId().orElse(null),
                    use.getStatus().name(),
                    use.getDiscount().amount(),
                    use.getDiscount().currency().getCurrencyCode())));
  }

  /**
   * How a coupon has been used.
   *
   * @param held uses held by orders that wait for payment
   * @param used uses kept by paid orders
   * @param released uses given back
   * @param discounts the discount paid orders kept, one total per currency
   */
  @Schema(name = "CouponStatsResponse")
  public record StatsResponse(long held, long used, long released, List<Amount> discounts) {

    static StatsResponse from(CouponStats stats) {
      return new StatsResponse(
          stats.held(),
          stats.used(),
          stats.released(),
          stats.discounts().stream().map(Amount::from).toList());
    }
  }

  /**
   * An amount of money.
   *
   * @param amount the amount
   * @param currency the ISO 4217 currency
   */
  public record Amount(BigDecimal amount, String currency) {

    static Amount from(Money money) {
      return new Amount(money.amount(), money.currency().getCurrencyCode());
    }
  }

  /**
   * One page of a coupon's uses.
   *
   * @param content the uses, newest first
   * @param next the cursor of the next page, or none on the last page
   */
  public record UsePage(List<UseResponse> content, String next) {}

  /**
   * One order's use of a coupon.
   *
   * @param orderId the order
   * @param customerId the signed-in customer, or none for a guest
   * @param status where the use stands
   * @param discount what the order got off
   * @param usedAt when the order took the coupon
   */
  public record UseResponse(
      UUID orderId, UUID customerId, RedemptionStatus status, Amount discount, Instant usedAt) {

    static UseResponse from(CouponRedemption use) {
      return new UseResponse(
          use.getOrderId(),
          use.getCustomerId().orElse(null),
          use.getStatus(),
          Amount.from(use.getDiscount()),
          use.getCreatedAt());
    }
  }
}
