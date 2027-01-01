package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.location.NamedLocations;
import dev.manish.dishpatch.location.NamedLocations.NamedLocation;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.application.SalesReports;
import dev.manish.dishpatch.order.application.SalesReports.BestSeller;
import dev.manish.dishpatch.order.application.SalesReports.CurrencyReport;
import dev.manish.dishpatch.order.application.SalesReports.SalesReport;
import dev.manish.dishpatch.order.application.SalesReports.Slice;
import dev.manish.dishpatch.order.application.SalesReports.Totals;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.mcp.ToolCaller;
import dev.manish.dishpatch.shared.mcp.ToolText;
import dev.manish.dishpatch.shared.security.StaffMember;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** What a chat assistant may ask about sales (KAN-397): the admin's own report, as text. */
@Component
public class SalesTools {

  /** The most locations that get figures of their own in one answer. */
  static final int MOST_LOCATIONS = 20;

  private static final int PERCENT_POINTS = 2;

  private final ToolCaller caller;
  private final NamedLocations locations;
  private final SalesReports reports;
  private final Clock clock;

  /**
   * Creates the tools.
   *
   * @param caller whom they answer
   * @param locations finds the locations by name
   * @param reports works out the figures
   * @param clock decides whether the period is over
   */
  SalesTools(ToolCaller caller, NamedLocations locations, SalesReports reports, Clock clock) {
    this.caller = caller;
    this.locations = locations;
    this.reports = reports;
    this.clock = clock;
  }

  /**
   * The sales of a period, beside the period before.
   *
   * @param location only this location
   * @param from the first day
   * @param to the last day
   * @return the figures
   */
  @McpTool(
      name = "dishpatch_get_sales_summary",
      title = "Sales summary",
      description =
          "Sales for a range of days, next to the period before: orders, sales, tax, average order,"
              + " new and returning guests, cancellations, refunds, best sellers, busiest hours and"
              + " weekdays, and sales by order type and way to pay. Gives all of the person's"
              + " locations together and each one alone, or only the location named. Counts orders"
              + " placed through this system, and nothing sold elsewhere.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Sales summary",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public SalesAnswer getSalesSummary(
      @McpToolParam(
              required = false,
              description = "The name of one location. Leave it out for all of the person's.")
          @Nullable String location,
      @McpToolParam(
              required = false,
              description =
                  "The first day, such as 2026-03-01, in each location's time zone. Leave it out"
                      + " for the 30 days up to the last day.")
          @Nullable LocalDate from,
      @McpToolParam(
              required = false,
              description =
                  "The last day, at most 366 days after the first. For one day, the same as the"
                      + " first. Leave it out for today.")
          @Nullable LocalDate to) {
    StaffMember person = caller.person();
    List<NamedLocation> chosen = locations.chooseWithArchived(person, location);
    boolean one = location != null && !location.isBlank();
    SalesReport together =
        report(person, from, to, one ? Optional.of(chosen.getFirst().id()) : Optional.empty());
    if (chosen.stream().allMatch(place -> today(place).isBefore(together.from()))) {
      throw new DomainException(
          OrderErrorCode.REPORT_RANGE_INVALID, "This period has not begun yet, so it has no sales");
    }
    List<String> notes = new ArrayList<>();
    List<LocationSales> each = new ArrayList<>();
    if (chosen.size() > MOST_LOCATIONS) {
      notes.add(
          "There are more than %d locations, so none is shown alone. Name one to see its sales."
              .formatted(MOST_LOCATIONS));
    } else {
      for (NamedLocation place : chosen) {
        SalesReport alone =
            chosen.size() == 1
                ? together
                : report(person, together.from(), together.to(), Optional.of(place.id()));
        // An archived location matters only while its old orders are part of the figures.
        if (!place.archived() || !alone.currencies().isEmpty()) {
          each.add(LocationSales.of(place, zone(place), alone));
        }
      }
    }
    if (chosen.stream().anyMatch(place -> !today(place).isAfter(together.to()))) {
      notes.add(
          "The period is not over: these are the sales so far, and the period before is counted up"
              + " to the same time of day.");
    }
    if (together.currencies().isEmpty()) {
      notes.add("There were no orders in this period or the one before.");
    }
    return new SalesAnswer(
        new Days(together.from().toString(), together.to().toString()),
        new Days(together.previousFrom().toString(), together.previousTo().toString()),
        one ? chosen.getFirst().name() : "all of the person's locations together",
        together.currencies().stream().map(CurrencySales::of).toList(),
        each,
        notes);
  }

  private SalesReport report(
      StaffMember person, @Nullable LocalDate from, @Nullable LocalDate to, Optional<UUID> place) {
    return reports.report(person, Optional.ofNullable(from), Optional.ofNullable(to), place);
  }

  private LocalDate today(NamedLocation place) {
    return LocalDate.now(clock.withZone(reports.zoneOf(place.id())));
  }

  private String zone(NamedLocation place) {
    return reports.zoneOf(place.id()).getId();
  }

  private static String money(BigDecimal amount, String currency) {
    return ToolText.money(amount, Currency.getInstance(currency));
  }

  /**
   * Sales, together and by location.
   *
   * @param period the days reported
   * @param periodBefore the days they are compared with
   * @param totalsAreFor what the totals cover
   * @param totals the figures together, one entry per currency
   * @param byLocation each location alone
   * @param notes what to know before quoting the figures
   */
  public record SalesAnswer(
      Days period,
      Days periodBefore,
      String totalsAreFor,
      List<CurrencySales> totals,
      List<LocationSales> byLocation,
      List<String> notes) {}

  /**
   * A range of days in each location's own time zone.
   *
   * @param from the first day
   * @param to the last day
   */
  public record Days(String from, String to) {}

  /**
   * One location alone.
   *
   * @param location its name
   * @param timeZone the zone its days are counted in
   * @param archived whether it is closed for good
   * @param sales its figures, one entry per currency; none when it had no orders in either period
   */
  public record LocationSales(
      String location, String timeZone, boolean archived, List<TwoPeriods> sales) {

    static LocationSales of(NamedLocation place, String zone, SalesReport report) {
      return new LocationSales(
          place.name(),
          zone,
          place.archived(),
          report.currencies().stream()
              .map(currency ->
                  new TwoPeriods(
                      Figures.of(currency.totals(), currency.currency()),
                      Figures.of(currency.previous(), currency.currency())))
              .toList());
    }
  }

  /**
   * A period beside the one before.
   *
   * @param now the period asked about
   * @param before the period before
   */
  public record TwoPeriods(Figures now, Figures before) {}

  /**
   * The figures in one currency.
   *
   * @param now the period asked about
   * @param before the period before
   * @param byHour the hours that had orders, on the location's clock
   * @param byWeekday the weekdays that had orders
   * @param byOrderType pickup, delivery and orders to eat in
   * @param byWayToPay each way to pay; the restaurant's own ones by their names
   * @param mostSold the items sold most often
   * @param mostEarned the items that brought in most
   */
  public record CurrencySales(
      Figures now,
      Figures before,
      List<Part> byHour,
      List<Part> byWeekday,
      List<Part> byOrderType,
      List<Part> byWayToPay,
      List<Item> mostSold,
      List<Item> mostEarned) {

    static CurrencySales of(CurrencyReport report) {
      String currency = report.currency();
      return new CurrencySales(
          Figures.of(report.totals(), currency),
          Figures.of(report.previous(), currency),
          report.byHour().stream()
              .filter(hour -> hour.sales().orders() > 0)
              .map(hour -> Part.of(LocalTime.of(hour.hour(), 0).toString(), hour.sales(), currency))
              .toList(),
          report.byWeekday().stream()
              .filter(day -> day.sales().orders() > 0)
              .map(day -> Part.of(day.weekday().name(), day.sales(), currency))
              .toList(),
          report.byFulfillment().stream()
              .map(type -> Part.of(type.fulfillment().name(), type.sales(), currency))
              .toList(),
          Stream.concat(
                  report.byPaymentMethod().stream()
                      .filter(way -> way.paymentMethod() != PaymentMethod.CUSTOM_TENDER)
                      .map(way -> Part.of(way.paymentMethod().name(), way.sales(), currency)),
                  report.customTenders().stream()
                      .map(tender -> Part.of(tender.name(), tender.sales(), currency)))
              .toList(),
          report.topByQuantity().stream().map(item -> Item.of(item, currency)).toList(),
          report.topBySales().stream().map(item -> Item.of(item, currency)).toList());
    }
  }

  /**
   * What a period came to.
   *
   * @param orders orders that count as sales
   * @param sales their totals
   * @param foodSales their food and drink
   * @param tax the tax on them
   * @param deliveryServiceTax the part of it on orders paid to a delivery service
   * @param tips the tips on them
   * @param averageOrder food and drink for each order
   * @param returningGuestOrders orders from guests who had ordered before
   * @param newGuests guests who ordered for the first time
   * @param promoCodeOrders orders with a promo code
   * @param cancelledOrders cancelled orders
   * @param cancelledAmount what these came to
   * @param refunded money given back
   * @param averageMinutesToReady from a new order to ready
   */
  public record Figures(
      @Schema(description = "Not cancelled, and paid if paid by card") int orders,
      @Schema(description = "With tax, tips and fees, before refunds") String sales,
      @Schema(description = "Food and drink after discounts, before tax, tips and fees")
          String foodSales,
      String tax,
      @Schema(
              description =
                  "The part of tax on orders paid to Grubhub, DoorDash or Uber Eats, which in most"
                      + " states pay it themselves")
          String deliveryServiceTax,
      String tips,
      @Schema(description = "foodSales for each order") String averageOrder,
      int returningGuestOrders,
      int newGuests,
      int promoCodeOrders,
      int cancelledOrders,
      String cancelledAmount,
      @Schema(description = "Given back on the period's orders, not yet taken off sales")
          String refunded,
      @Schema(
              requiredMode = RequiredMode.NOT_REQUIRED,
              description = "Left out when no order for right away was made ready")
          @Nullable Integer averageMinutesToReady) {

    static Figures of(Totals totals, String currency) {
      return new Figures(
          totals.orders(),
          money(totals.sales(), currency),
          money(totals.foodSales(), currency),
          money(totals.tax(), currency),
          money(totals.deliveryServiceTax(), currency),
          money(totals.tips(), currency),
          money(totals.averageOrder(), currency),
          totals.returningGuestOrders(),
          totals.newGuests(),
          totals.promoCodeOrders(),
          totals.cancelledOrders(),
          money(totals.cancelledAmount(), currency),
          money(totals.refunded(), currency),
          totals.averageMinutesToReady().orElse(null));
    }
  }

  /**
   * A part of the sales.
   *
   * @param name which part; for an hour, when it starts
   * @param orders its orders
   * @param sales their totals, before refunds
   */
  public record Part(String name, int orders, String sales) {

    static Part of(String name, Slice slice, String currency) {
      return new Part(name, slice.orders(), money(slice.sales(), currency));
    }
  }

  /**
   * An item that sold well.
   *
   * @param name the item
   * @param sold how many
   * @param foodSales what they came to after discounts, before tax
   * @param shareOfFoodSales their part of all food and drink sold
   */
  public record Item(String name, int sold, String foodSales, String shareOfFoodSales) {

    static Item of(BestSeller item, String currency) {
      return new Item(
          item.name(),
          item.sold(),
          money(item.foodSales(), currency),
          "%s%%"
              .formatted(
                  item.shareOfSales()
                      .movePointRight(PERCENT_POINTS)
                      .setScale(1, RoundingMode.HALF_UP)
                      .toPlainString()));
    }
  }
}
