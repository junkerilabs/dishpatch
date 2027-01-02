package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.DaySales;
import dev.manish.dishpatch.order.DaySalesReports;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * A location's day at its tills (KAN-496): managers and owners see everyone's sales, staff only the
 * orders they took themselves.
 */
@RestController
public class DaySalesController {

  private final DaySalesReports reports;
  private final ManagedLocations managedLocations;

  /**
   * Creates the controller.
   *
   * @param reports adds the day up
   * @param managedLocations which locations each person works at
   */
  public DaySalesController(DaySalesReports reports, ManagedLocations managedLocations) {
    this.reports = reports;
    this.managedLocations = managedLocations;
  }

  /**
   * What a location sold on one day.
   *
   * @param locationId the location
   * @param date the day, or today
   * @param mine whether a manager wants only their own
   * @param accessToken the staff member's token
   * @return the sales
   */
  @GetMapping("/api/v1/locations/{locationId}/day-sales")
  @PreAuthorize("hasRole('STAFF')")
  @Operation(
      operationId = "getDaySales",
      summary = "Show what a location sold on one day, by person, way to pay and dish",
      description =
          "Managers and owners see everyone's sales, which are those of getSalesReport for that"
              + " day, and staff only the orders they took themselves.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "The caller works at no such location",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public DaySalesResponse getDaySales(
      @PathVariable UUID locationId,
      @Parameter(description = "The day in the location's time zone; today when left out")
          @RequestParam(required = false)
          @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate date,
      @Parameter(description = "Only the caller's own, which is all that staff get anyway")
          @RequestParam(defaultValue = "false")
          boolean mine,
      @AuthenticationPrincipal Jwt accessToken) {
    StaffMember staff = StaffMember.signedIn(accessToken, managedLocations);
    if (!staff.worksAt(locationId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
    return DaySalesResponse.of(
        reports.of(
            locationId,
            Optional.ofNullable(date),
            mine || !staff.manager() ? Optional.of(staff.userId()) : Optional.empty()));
  }

  /**
   * A day's sales.
   *
   * @param date the day in the location's time zone
   * @param asOf when it was added up
   * @param currency the ISO 4217 code of the amounts
   * @param person whose sales these are; absent when they are everyone's
   * @param total everything together
   * @param sellers who sold it, the most first
   * @param payments how it was paid, the most first
   * @param dishes what was sold, the most first
   * @param takenOff what came off orders that the kitchen already had, the first first
   * @param tips who got tips, the most first
   * @param notSent what tills took without a connection that day and gave up, the first first
   */
  public record DaySalesResponse(
      LocalDate date,
      Instant asOf,
      @Schema(example = "USD") String currency,
      @Schema(description = "Whose sales these are; absent when they are everyone's") String person,
      DaySalesPart total,
      List<DaySalesSeller> sellers,
      List<DaySalesPayment> payments,
      List<DaySalesDish> dishes,
      @Schema(description = "What came off orders after the kitchen got it, the first first")
          List<DaySalesTakenOff> takenOff,
      @Schema(description = "Who got tips, the most first; nobody without any")
          List<DaySalesTips> tips,
      @Schema(
              description =
                  "What tills took without a connection that day, that was refused when it was"
                      + " sent, and that someone took off the till's list. It is in none of the"
                      + " sums")
          List<DaySalesNotSent> notSent) {

    static DaySalesResponse of(DaySales sales) {
      return new DaySalesResponse(
          sales.day(),
          sales.asOf(),
          sales.total().sales().currency().getCurrencyCode(),
          sales.person().orElse(null),
          DaySalesPart.of(sales.total()),
          sales.sellers().stream().map(DaySalesSeller::of).toList(),
          sales.payments().stream().map(DaySalesPayment::of).toList(),
          sales.dishes().stream().map(DaySalesDish::of).toList(),
          sales.takenOff().stream().map(DaySalesTakenOff::of).toList(),
          sales.tips().stream().map(DaySalesTips::of).toList(),
          sales.notSent().stream().map(DaySalesNotSent::of).toList());
    }
  }

  /**
   * What a part of the orders came to.
   *
   * @param orders how many count as sales: not cancelled, and paid if paid by card online
   * @param sales their totals, before refunds
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param refunded what was given back
   */
  public record DaySalesPart(
      int orders, BigDecimal sales, BigDecimal foodSales, BigDecimal refunded) {

    static DaySalesPart of(DaySales.Part part) {
      return new DaySalesPart(
          part.orders(),
          part.sales().amount(),
          part.foodSales().amount(),
          part.refunded().amount());
    }
  }

  /**
   * The orders of one person, or those nobody took.
   *
   * @param personId the staff member; absent for orders that customers placed themselves
   * @param name their name; absent for such orders, and when the account was deleted
   * @param channel where the orders came from
   * @param part what they came to
   */
  public record DaySalesSeller(
      @Schema(description = "Absent for orders that customers placed themselves") UUID personId,
      String name,
      OrderChannel channel,
      DaySalesPart part) {

    static DaySalesSeller of(DaySales.Seller seller) {
      return new DaySalesSeller(
          seller.person().orElse(null),
          seller.name().orElse(null),
          seller.channel(),
          DaySalesPart.of(seller.part()));
    }
  }

  /**
   * The orders paid one way.
   *
   * @param paymentMethod how they are paid, or are to be paid
   * @param name what the location calls it; only with {@code CUSTOM_TENDER}
   * @param part what they came to
   */
  public record DaySalesPayment(
      PaymentMethod paymentMethod,
      @Schema(description = "Only with CUSTOM_TENDER: what the location calls it") String name,
      DaySalesPart part) {

    static DaySalesPayment of(DaySales.Payment payment) {
      return new DaySalesPayment(
          PaymentMethod.valueOf(payment.method()),
          payment.name().orElse(null),
          DaySalesPart.of(payment.part()));
    }
  }

  /**
   * A dish that was sold.
   *
   * @param menuItemId the menu item; absent for one that staff named and priced themselves
   * @param name its newest name on the orders
   * @param sold how many
   * @param foodSales what they came to after discounts, before tax
   */
  public record DaySalesDish(UUID menuItemId, String name, int sold, BigDecimal foodSales) {

    static DaySalesDish of(DaySales.Dish dish) {
      return new DaySalesDish(
          dish.itemId().orElse(null), dish.name(), dish.sold(), dish.foodSales().amount());
    }
  }

  /**
   * A dish that came off an order after the kitchen got it.
   *
   * @param at when
   * @param orderNumber the order
   * @param dish the dish
   * @param quantity how many
   * @param amount what they cost on the order, before discounts and tax
   * @param by who took it off; absent when the account was deleted
   * @param approvedBy the manager who agreed; absent when nobody had to
   * @param reason why
   */
  public record DaySalesTakenOff(
      Instant at,
      String orderNumber,
      String dish,
      int quantity,
      BigDecimal amount,
      String by,
      @Schema(description = "The manager who agreed; absent when nobody had to") String approvedBy,
      String reason) {

    static DaySalesTakenOff of(DaySales.TakenOff off) {
      return new DaySalesTakenOff(
          off.at(),
          off.orderNumber(),
          off.dish(),
          off.quantity(),
          off.amount().amount(),
          off.by().orElse(null),
          off.approvedBy().orElse(null),
          off.reason());
    }
  }

  /**
   * An order that a till took without a connection and gave up.
   *
   * @param takenAt when the till took it
   * @param number the number the till gave it
   * @param total what the till showed the guest
   * @param cashTaken the cash that went into the till
   * @param by who took it off the till's list; absent when the account was deleted
   * @param reason why it was refused
   */
  public record DaySalesNotSent(
      Instant takenAt,
      String number,
      BigDecimal total,
      BigDecimal cashTaken,
      String by,
      String reason) {

    static DaySalesNotSent of(DaySales.NotSent order) {
      return new DaySalesNotSent(
          order.takenAt(),
          order.number(),
          order.total().amount(),
          order.cashTaken().amount(),
          order.by().orElse(null),
          order.reason());
    }
  }

  /**
   * One person's tips, or those on orders that nobody took.
   *
   * @param personId the staff member; absent for orders that customers placed themselves
   * @param name their name; absent for such orders, and when the account was deleted
   * @param channel where the orders came from
   * @param onOrders the tips on orders, paid by card
   * @param cash the cash tips that the person declared at the time clock
   */
  public record DaySalesTips(
      @Schema(description = "Absent for orders that customers placed themselves") UUID personId,
      String name,
      OrderChannel channel,
      @Schema(description = "The tips on their orders, without those refunded altogether")
          BigDecimal onOrders,
      @Schema(
              description =
                  "The cash tips they declared when they clocked out, for the shifts that began"
                      + " that day; absent when they said nothing")
          BigDecimal cash) {

    static DaySalesTips of(DaySales.Tips tips) {
      return new DaySalesTips(
          tips.person().orElse(null),
          tips.name().orElse(null),
          tips.channel(),
          tips.onOrders().amount(),
          tips.cash().map(Money::amount).orElse(null));
    }
  }
}
