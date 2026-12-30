package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.application.OrderAnalytics;
import dev.manish.dishpatch.order.application.OrderAnalytics.LocationDay;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.domain.SalesFilter;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Daily order counts and sales for owners and managers (KAN-212), so they can see how their
 * locations are doing without exporting orders.
 */
@RestController
public class OrderAnalyticsController {

  private final OrderAnalytics analytics;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param analytics sums the orders
   * @param managedLocations the locations a manager manages
   */
  public OrderAnalyticsController(OrderAnalytics analytics, ManagedLocations managedLocations) {
    this.analytics = analytics;
    this.managedLocations = managedLocations;
  }

  /**
   * Orders and sales per day, location and fulfillment, each location's days in its own zone.
   *
   * @param from the first day, or 30 days up to the last
   * @param to the last day, at most 366 days after the first, or today
   * @param locationId only this location
   * @param channel only orders placed this way
   * @param paymentMethod only orders paid in one of these ways
   * @param accessToken the signed-in owner or manager
   * @return the days that had orders
   */
  @GetMapping("/api/v1/orders/analytics")
  @PreAuthorize("hasAnyRole('MANAGER', 'OWNER')")
  @Operation(
      operationId = "getOrderAnalytics",
      summary = "Count orders and sales per day at the caller's locations")
  public OrderAnalyticsResponse getOrderAnalytics(
      @Parameter(
              description =
                  "The first day, in each location's own time zone; 30 days up to the last if"
                      + " left out")
          @RequestParam(required = false)
          @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate from,
      @Parameter(description = "The last day, at most 366 days after the first; today if left out")
          @RequestParam(required = false)
          @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate to,
      @Parameter(description = "Only this location") @RequestParam(required = false)
          UUID locationId,
      @Parameter(description = "Only orders placed on the website, at a till or in an app")
          @RequestParam(required = false)
          OrderChannel channel,
      @Parameter(
              description =
                  "Only orders paid in one of these ways, such as the three CASH ones for all cash;"
                      + " every way if left out")
          @RequestParam(required = false)
          Set<PaymentMethod> paymentMethod,
      @AuthenticationPrincipal Jwt accessToken) {
    List<LocationDay> days =
        analytics.daily(
            StaffMember.signedIn(accessToken, managedLocations),
            Optional.ofNullable(from),
            Optional.ofNullable(to),
            Optional.ofNullable(locationId),
            SalesFilter.of(channel, paymentMethod));
    return new OrderAnalyticsResponse(days.stream().map(OrderDayResponse::of).toList());
  }

  /**
   * The report.
   *
   * @param days a row per location, day and fulfillment that had orders, oldest first
   */
  public record OrderAnalyticsResponse(List<OrderDayResponse> days) {}

  /**
   * One location's orders of one fulfillment on one day.
   *
   * @param locationId the location
   * @param date the day in the location's time zone
   * @param fulfillment pickup, delivery or for here
   * @param currency the currency of the amounts
   * @param orders orders that count as sales: not cancelled, and paid if paid by card
   * @param sales what those orders came to, before refunds
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param cancelledOrders cancelled orders
   * @param cancelledAmount what the cancelled orders came to
   * @param refunded money given back on the day's orders
   * @param cateringOrders how many of {@code orders} were for catering
   * @param cateringSales how much of {@code sales} was catering
   */
  public record OrderDayResponse(
      UUID locationId,
      LocalDate date,
      Fulfillment fulfillment,
      String currency,
      int orders,
      BigDecimal sales,
      BigDecimal foodSales,
      int cancelledOrders,
      BigDecimal cancelledAmount,
      BigDecimal refunded,
      int cateringOrders,
      BigDecimal cateringSales) {

    static OrderDayResponse of(LocationDay day) {
      return new OrderDayResponse(
          day.locationId(),
          day.day(),
          day.fulfillment(),
          day.currency(),
          day.orders(),
          day.sales(),
          day.foodSales(),
          day.cancelledOrders(),
          day.cancelledAmount(),
          day.refunded(),
          day.cateringOrders(),
          day.cateringSales());
    }
  }
}
