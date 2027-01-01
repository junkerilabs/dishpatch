package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.OrderTender;
import dev.manish.dishpatch.order.application.SalesReports;
import dev.manish.dishpatch.order.application.SalesReports.BestSeller;
import dev.manish.dishpatch.order.application.SalesReports.ChannelSales;
import dev.manish.dishpatch.order.application.SalesReports.CurrencyReport;
import dev.manish.dishpatch.order.application.SalesReports.CustomTenderSales;
import dev.manish.dishpatch.order.application.SalesReports.FulfillmentSales;
import dev.manish.dishpatch.order.application.SalesReports.HourSales;
import dev.manish.dishpatch.order.application.SalesReports.PaymentMethodSales;
import dev.manish.dishpatch.order.application.SalesReports.PersonDiscounts;
import dev.manish.dishpatch.order.application.SalesReports.SalesReport;
import dev.manish.dishpatch.order.application.SalesReports.Slice;
import dev.manish.dishpatch.order.application.SalesReports.StaffDiscountSales;
import dev.manish.dishpatch.order.application.SalesReports.TaxExemptOrder;
import dev.manish.dishpatch.order.application.SalesReports.TillPaymentSales;
import dev.manish.dishpatch.order.application.SalesReports.Totals;
import dev.manish.dishpatch.order.application.SalesReports.WeekdayHourSales;
import dev.manish.dishpatch.order.application.SalesReports.WeekdaySales;
import dev.manish.dishpatch.order.domain.GivenDiscount;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.domain.SalesFilter;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * When the caller's locations sell, what sells and who comes back (KAN-316), for owners and
 * managers.
 */
@RestController
public class SalesReportController {

  private final SalesReports reports;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param reports works out the figures
   * @param managedLocations the locations a manager manages
   */
  public SalesReportController(SalesReports reports, ManagedLocations managedLocations) {
    this.reports = reports;
    this.managedLocations = managedLocations;
  }

  /**
   * The sales of a range of days, against the period before.
   *
   * @param from the first day, or 30 days up to the last
   * @param to the last day, at most 366 days after the first, or today
   * @param locationId only this location
   * @param channel only orders placed this way
   * @param paymentMethod only orders paid in one of these ways
   * @param accessToken the signed-in owner or manager
   * @return the report
   */
  @GetMapping("/api/v1/orders/analytics/summary")
  @PreAuthorize("hasAnyRole('MANAGER', 'OWNER')")
  @Operation(
      operationId = "getSalesReport",
      summary = "Report sales by hour and weekday, best sellers and returning guests",
      description =
          "Covers the caller's locations, each in its own time zone. It is compared with as many"
              + " days just before, or for one day with the same weekday a week before; while the"
              + " range is not over, both stop at the current time of day.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "400",
      description = "The range ends before it starts or is longer than 366 days",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "403",
      description = "The caller is not an owner, or not a manager of the location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public SalesReportResponse getSalesReport(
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
    return SalesReportResponse.of(
        reports.report(
            StaffMember.signedIn(accessToken, managedLocations),
            Optional.ofNullable(from),
            Optional.ofNullable(to),
            Optional.ofNullable(locationId),
            SalesFilter.of(channel, paymentMethod)));
  }

  /**
   * The report.
   *
   * @param from the first day
   * @param to the last day
   * @param previousFrom the first day of the period it is compared with
   * @param previousTo the last day of that period
   * @param currencies the figures, one per currency that had orders in either period
   */
  public record SalesReportResponse(
      LocalDate from,
      LocalDate to,
      LocalDate previousFrom,
      LocalDate previousTo,
      List<SalesCurrencyResponse> currencies) {

    static SalesReportResponse of(SalesReport report) {
      return new SalesReportResponse(
          report.from(),
          report.to(),
          report.previousFrom(),
          report.previousTo(),
          report.currencies().stream().map(SalesCurrencyResponse::of).toList());
    }
  }

  /**
   * The figures in one currency.
   *
   * @param currency the currency of the amounts
   * @param totals the whole range
   * @param previous the whole period before
   * @param byHour all 24 hours of the day
   * @param byWeekday Monday to Sunday
   * @param byWeekdayAndHour the hours of each weekday that had orders
   * @param byFulfillment pickup, delivery and, once there are any, orders to eat in
   * @param byPaymentMethod each way to pay
   * @param byChannel the website and, once there are any orders from them, tills and apps
   * @param staffDiscounts what staff took off orders, by reason, the costliest first; empty for
   *     nothing
   * @param discountsByPerson the same by who took it off, whoever gave most first; empty for
   *     nothing
   * @param taxExempt the orders without sales tax because their buyer is exempt, newest first;
   *     empty for none
   * @param customTenders what was paid with the restaurant's own ways to pay, by name, the most
   *     first; together the CUSTOM_TENDER of {@code byPaymentMethod}; empty for nothing
   * @param tillPayments what tills took, by the way each payment was made, the most first; empty
   *     for nothing
   * @param topByQuantity the ten items sold most often
   * @param topBySales the ten items that brought in most
   */
  public record SalesCurrencyResponse(
      String currency,
      SalesTotalsResponse totals,
      SalesTotalsResponse previous,
      List<SalesHourResponse> byHour,
      List<SalesWeekdayResponse> byWeekday,
      List<SalesWeekdayHourResponse> byWeekdayAndHour,
      List<SalesFulfillmentResponse> byFulfillment,
      List<SalesPaymentMethodResponse> byPaymentMethod,
      List<SalesChannelResponse> byChannel,
      List<SalesStaffDiscountResponse> staffDiscounts,
      List<SalesPersonDiscountsResponse> discountsByPerson,
      @Schema(
              description =
                  "The orders without sales tax because their buyer is exempt from it, for the"
                      + " accountant: the newest first, at most 1,000. Together they are"
                      + " taxExemptSales in totals")
          List<SalesTaxExemptResponse> taxExempt,
      List<SalesCustomTenderResponse> customTenders,
      @Schema(
              description =
                  "What tills took for these orders, by the way each payment was made, the most"
                      + " first. An order paid in several ways, which byPaymentMethod calls SPLIT,"
                      + " counts here with each of its payments")
          List<SalesTillPaymentResponse> tillPayments,
      List<BestSellerResponse> topByQuantity,
      List<BestSellerResponse> topBySales) {

    static SalesCurrencyResponse of(CurrencyReport report) {
      return new SalesCurrencyResponse(
          report.currency(),
          SalesTotalsResponse.of(report.totals()),
          SalesTotalsResponse.of(report.previous()),
          report.byHour().stream().map(SalesHourResponse::of).toList(),
          report.byWeekday().stream().map(SalesWeekdayResponse::of).toList(),
          report.byWeekdayAndHour().stream().map(SalesWeekdayHourResponse::of).toList(),
          report.byFulfillment().stream().map(SalesFulfillmentResponse::of).toList(),
          report.byPaymentMethod().stream().map(SalesPaymentMethodResponse::of).toList(),
          report.byChannel().stream().map(SalesChannelResponse::of).toList(),
          report.staffDiscounts().stream().map(SalesStaffDiscountResponse::of).toList(),
          report.discountsByPerson().stream().map(SalesPersonDiscountsResponse::of).toList(),
          report.taxExempt().stream().map(SalesTaxExemptResponse::of).toList(),
          report.customTenders().stream().map(SalesCustomTenderResponse::of).toList(),
          report.tillPayments().stream().map(SalesTillPaymentResponse::of).toList(),
          report.topByQuantity().stream().map(BestSellerResponse::of).toList(),
          report.topBySales().stream().map(BestSellerResponse::of).toList());
    }
  }

  /**
   * What staff took off orders for one reason.
   *
   * @param reason why
   * @param orders how many orders that were not cancelled
   * @param amount what came off them, before tax
   */
  public record SalesStaffDiscountResponse(
      GivenDiscount.Reason reason, int orders, BigDecimal amount) {

    static SalesStaffDiscountResponse of(StaffDiscountSales discounts) {
      return new SalesStaffDiscountResponse(
          discounts.reason(), discounts.orders(), discounts.amount());
    }
  }

  /**
   * What one staff member took off orders and dishes that were not cancelled.
   *
   * @param userId who; absent for discounts from before orders kept that
   * @param name their name; absent when nobody knows
   * @param orders how many orders it came off
   * @param amount all that came off, before tax
   * @param wholeOrders the part of it that came off whole orders
   * @param dishes the part that came off dishes that still cost something
   * @param freeDishes how many dishes they gave away
   * @param freeAmount what those cost
   */
  public record SalesPersonDiscountsResponse(
      @Schema(description = "Absent for discounts from before orders kept who gave them")
          UUID userId,
      @Schema(description = "Absent when nobody knows") String name,
      int orders,
      BigDecimal amount,
      @Schema(description = "The part of amount that came off whole orders") BigDecimal wholeOrders,
      @Schema(description = "The part that came off dishes that still cost something")
          BigDecimal dishes,
      @Schema(description = "How many dishes they gave away") int freeDishes,
      @Schema(description = "What the free dishes cost, part of amount") BigDecimal freeAmount) {

    static SalesPersonDiscountsResponse of(PersonDiscounts discounts) {
      return new SalesPersonDiscountsResponse(
          discounts.person().orElse(null),
          discounts.name().orElse(null),
          discounts.orders(),
          discounts.amount(),
          discounts.wholeOrders(),
          discounts.dishes(),
          discounts.freeDishes(),
          discounts.freeAmount());
    }
  }

  /**
   * An order without sales tax.
   *
   * @param orderId the order
   * @param orderNumber the number people call it by
   * @param placedAt when it was placed
   * @param name the exempt buyer
   * @param number the number of their exemption certificate
   * @param foodSales its food and drink after discounts
   * @param refunded what was given back of it
   */
  public record SalesTaxExemptResponse(
      UUID orderId,
      String orderNumber,
      Instant placedAt,
      String name,
      @Schema(description = "The number of their exemption certificate") String number,
      BigDecimal foodSales,
      BigDecimal refunded) {

    static SalesTaxExemptResponse of(TaxExemptOrder order) {
      return new SalesTaxExemptResponse(
          order.orderId(),
          order.orderNumber(),
          order.placedAt(),
          order.name(),
          order.number(),
          order.foodSales(),
          order.refunded());
    }
  }

  /**
   * What a period came to.
   *
   * @param orders orders that count as sales: not cancelled, and paid if paid by card
   * @param sales their totals, before refunds
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param tax the tax charged on them, before refunds
   * @param deliveryServiceTax the part of it on orders paid to a delivery service, which in most
   *     states collects that tax and pays it itself
   * @param taxExemptSales the part of {@code foodSales} without sales tax because the buyer is
   *     exempt from it
   * @param tips the tips on them, before refunds
   * @param serviceCharges the service charges on them, before tax and refunds
   * @param averageOrder {@code foodSales} for each order
   * @param returningGuestOrders orders from guests who had ordered there before
   * @param newGuests guests who ordered there for the first time; an order taken at a till without
   *     the guest's details counts as neither
   * @param promoCodeOrders orders with a promo code
   * @param cancelledOrders cancelled orders
   * @param cancelledAmount what the cancelled orders came to
   * @param refunded money given back on the period's orders
   * @param averageMinutesToReady from a new order to ready, without orders for a later time; left
   *     out when none was made ready
   */
  public record SalesTotalsResponse(
      int orders,
      BigDecimal sales,
      BigDecimal foodSales,
      BigDecimal tax,
      @Schema(
              description =
                  "The part of tax on orders paid to Grubhub, DoorDash or Uber Eats. In most states"
                      + " the service collects that tax and pays it itself")
          BigDecimal deliveryServiceTax,
      @Schema(
              description =
                  "The part of foodSales without sales tax because the buyer is exempt from it")
          BigDecimal taxExemptSales,
      @Schema(description = "The tips on these orders, before refunds") BigDecimal tips,
      @Schema(
              description =
                  "The service charges for tables on these orders, before tax and refunds")
          BigDecimal serviceCharges,
      BigDecimal averageOrder,
      int returningGuestOrders,
      int newGuests,
      int promoCodeOrders,
      int cancelledOrders,
      BigDecimal cancelledAmount,
      BigDecimal refunded,
      Integer averageMinutesToReady) {

    static SalesTotalsResponse of(Totals totals) {
      return new SalesTotalsResponse(
          totals.orders(),
          totals.sales(),
          totals.foodSales(),
          totals.tax(),
          totals.deliveryServiceTax(),
          totals.taxExemptSales(),
          totals.tips(),
          totals.serviceCharges(),
          totals.averageOrder(),
          totals.returningGuestOrders(),
          totals.newGuests(),
          totals.promoCodeOrders(),
          totals.cancelledOrders(),
          totals.cancelledAmount(),
          totals.refunded(),
          totals.averageMinutesToReady().orElse(null));
    }
  }

  /**
   * One hour of the day.
   *
   * @param hour the local hour, from 0
   * @param orders orders that count as sales
   * @param sales their totals, before refunds
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param averageOrder {@code foodSales} for each order
   */
  public record SalesHourResponse(
      int hour, int orders, BigDecimal sales, BigDecimal foodSales, BigDecimal averageOrder) {

    static SalesHourResponse of(HourSales hour) {
      Slice sales = hour.sales();
      return new SalesHourResponse(
          hour.hour(), sales.orders(), sales.sales(), sales.foodSales(), sales.averageOrder());
    }
  }

  /**
   * One day of the week.
   *
   * @param weekday the local weekday
   * @param days how many of them the range has had so far, to work out an average day
   * @param orders orders that count as sales
   * @param sales their totals, before refunds
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param averageOrder {@code foodSales} for each order
   */
  public record SalesWeekdayResponse(
      DayOfWeek weekday,
      int days,
      int orders,
      BigDecimal sales,
      BigDecimal foodSales,
      BigDecimal averageOrder) {

    static SalesWeekdayResponse of(WeekdaySales day) {
      Slice sales = day.sales();
      return new SalesWeekdayResponse(
          day.weekday(),
          day.days(),
          sales.orders(),
          sales.sales(),
          sales.foodSales(),
          sales.averageOrder());
    }
  }

  /**
   * One hour of one day of the week.
   *
   * @param weekday the local weekday
   * @param hour the local hour, from 0
   * @param orders orders that count as sales
   * @param sales their totals, before refunds
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param averageOrder {@code foodSales} for each order
   */
  public record SalesWeekdayHourResponse(
      DayOfWeek weekday,
      int hour,
      int orders,
      BigDecimal sales,
      BigDecimal foodSales,
      BigDecimal averageOrder) {

    static SalesWeekdayHourResponse of(WeekdayHourSales hour) {
      Slice sales = hour.sales();
      return new SalesWeekdayHourResponse(
          hour.weekday(),
          hour.hour(),
          sales.orders(),
          sales.sales(),
          sales.foodSales(),
          sales.averageOrder());
    }
  }

  /**
   * Pickup or delivery.
   *
   * @param fulfillment which
   * @param orders orders that count as sales
   * @param sales their totals, before refunds
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param averageOrder {@code foodSales} for each order
   */
  public record SalesFulfillmentResponse(
      Fulfillment fulfillment,
      int orders,
      BigDecimal sales,
      BigDecimal foodSales,
      BigDecimal averageOrder) {

    static SalesFulfillmentResponse of(FulfillmentSales part) {
      Slice sales = part.sales();
      return new SalesFulfillmentResponse(
          part.fulfillment(),
          sales.orders(),
          sales.sales(),
          sales.foodSales(),
          sales.averageOrder());
    }
  }

  /**
   * One way to pay.
   *
   * @param paymentMethod which
   * @param orders orders that count as sales
   * @param sales their totals, before refunds
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param averageOrder {@code foodSales} for each order
   * @param refunded money given back on these orders
   */
  public record SalesPaymentMethodResponse(
      PaymentMethod paymentMethod,
      int orders,
      BigDecimal sales,
      BigDecimal foodSales,
      BigDecimal averageOrder,
      BigDecimal refunded) {

    static SalesPaymentMethodResponse of(PaymentMethodSales part) {
      Slice sales = part.sales();
      return new SalesPaymentMethodResponse(
          part.paymentMethod(),
          sales.orders(),
          sales.sales(),
          sales.foodSales(),
          sales.averageOrder(),
          sales.refunded());
    }
  }

  /**
   * One of the restaurant's own ways to pay.
   *
   * @param name what it is called
   * @param orders orders that count as sales
   * @param sales their totals, before refunds
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param averageOrder {@code foodSales} for each order
   * @param refunded what was given back on these orders
   */
  public record SalesCustomTenderResponse(
      String name,
      int orders,
      BigDecimal sales,
      BigDecimal foodSales,
      BigDecimal averageOrder,
      BigDecimal refunded) {

    static SalesCustomTenderResponse of(CustomTenderSales tender) {
      Slice sales = tender.sales();
      return new SalesCustomTenderResponse(
          tender.name(),
          sales.orders(),
          sales.sales(),
          sales.foodSales(),
          sales.averageOrder(),
          sales.refunded());
    }
  }

  /**
   * What tills took in one way, to compare with the card machine's own total and the drawers.
   *
   * @param type what the payments were made with
   * @param tenderName what the restaurant's own way to pay is called; absent for any other
   * @param payments how many
   * @param amount what they came to, tips included, before refunds
   * @param tips the tips in it
   * @param refunded what was refunded of them
   */
  public record SalesTillPaymentResponse(
      OrderTender.Type type,
      String tenderName,
      int payments,
      BigDecimal amount,
      BigDecimal tips,
      BigDecimal refunded) {

    static SalesTillPaymentResponse of(TillPaymentSales sales) {
      return new SalesTillPaymentResponse(
          sales.type(),
          sales.tenderName().orElse(null),
          sales.payments(),
          sales.amount(),
          sales.tips(),
          sales.refunded());
    }
  }

  /**
   * One way to order.
   *
   * @param channel the website, a till or an app
   * @param orders orders that count as sales
   * @param sales their totals, before refunds
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param averageOrder {@code foodSales} for each order
   * @param refunded money given back on these orders
   */
  public record SalesChannelResponse(
      OrderChannel channel,
      int orders,
      BigDecimal sales,
      BigDecimal foodSales,
      BigDecimal averageOrder,
      BigDecimal refunded) {

    static SalesChannelResponse of(ChannelSales part) {
      Slice sales = part.sales();
      return new SalesChannelResponse(
          part.channel(),
          sales.orders(),
          sales.sales(),
          sales.foodSales(),
          sales.averageOrder(),
          sales.refunded());
    }
  }

  /**
   * An item that sold well.
   *
   * @param menuItemId the item; absent for one that staff named and priced themselves
   * @param name its newest name on the orders
   * @param sold how many
   * @param foodSales what they came to after discounts, before tax
   * @param shareOfSales their part of all food and drink sold, from 0 to 1
   */
  public record BestSellerResponse(
      UUID menuItemId, String name, int sold, BigDecimal foodSales, BigDecimal shareOfSales) {

    static BestSellerResponse of(BestSeller item) {
      return new BestSellerResponse(
          item.menuItemId(), item.name(), item.sold(), item.foodSales(), item.shareOfSales());
    }
  }
}
