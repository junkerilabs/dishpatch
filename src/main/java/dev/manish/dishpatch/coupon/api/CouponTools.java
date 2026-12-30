package dev.manish.dishpatch.coupon.api;

import dev.manish.dishpatch.coupon.application.CouponAdmin;
import dev.manish.dishpatch.coupon.application.CouponReports;
import dev.manish.dishpatch.coupon.domain.Coupon;
import dev.manish.dishpatch.coupon.domain.CouponScopes;
import dev.manish.dishpatch.coupon.domain.CouponStats;
import dev.manish.dishpatch.coupon.domain.CouponTerms;
import dev.manish.dishpatch.shared.mcp.RestaurantDefaults;
import dev.manish.dishpatch.shared.mcp.RestaurantDefaults.Defaults;
import dev.manish.dishpatch.shared.mcp.ToolCaller;
import dev.manish.dishpatch.shared.mcp.ToolCursor;
import dev.manish.dishpatch.shared.mcp.ToolText;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;

/**
 * What a chat assistant may ask about coupon codes (KAN-398). Only for owners, like the coupons in
 * the admin.
 */
@Component
@PreAuthorize("hasRole('OWNER')")
public class CouponTools {

  private static final int PAGE_SIZE = 25;

  private final ToolCaller caller;
  private final RestaurantDefaults defaults;
  private final CouponAdmin coupons;
  private final CouponReports reports;

  /**
   * Creates the tools.
   *
   * @param caller whom they answer
   * @param defaults the restaurant's time zone and currency
   * @param coupons reads the coupons
   * @param reports counts their uses
   */
  CouponTools(
      ToolCaller caller, RestaurantDefaults defaults, CouponAdmin coupons, CouponReports reports) {
    this.caller = caller;
    this.defaults = defaults;
    this.coupons = coupons;
    this.reports = reports;
  }

  /**
   * The coupon codes.
   *
   * @param archived whether to list the archived ones instead
   * @param cursor where the page starts
   * @return the coupons by code
   */
  @McpTool(
      name = "dishpatch_list_coupons",
      title = "Coupon codes",
      description =
          "Lists the coupon codes by name, twenty-five to a page: what each takes off, when"
              + " it can be used, its limits and how often it was used. Only an owner can ask.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Coupon codes",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public CouponsAnswer listCoupons(
      @McpToolParam(
              required = false,
              description = "True to list the archived codes instead of the ones guests can use.")
          @Nullable Boolean archived,
      @McpToolParam(
              required = false,
              description =
                  "The nextCursor of the previous answer, for the page after it. Keep the rest the"
                      + " same.")
          @Nullable String cursor) {
    StaffMember person = caller.person();
    Defaults restaurant = defaults.of(person);
    Page<Coupon> page =
        coupons.list(
            Boolean.TRUE.equals(archived),
            PageRequest.of(ToolCursor.page(cursor, person), PAGE_SIZE));
    return new CouponsAnswer(
        restaurant.timeZone().getId(),
        page.getTotalElements(),
        page.getContent().stream().map(coupon -> CouponDetail.of(coupon, restaurant)).toList(),
        ToolCursor.nextPage(page, person));
  }

  /**
   * How one coupon did.
   *
   * @param code its code
   * @return its uses and what it took off
   */
  @McpTool(
      name = "dishpatch_get_coupon_stats",
      title = "How a coupon code did",
      description =
          "Tells how often one coupon code was used since it was made and how much it took"
              + " off orders in all. Only an owner can ask.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "How a coupon code did",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public CouponAnswer getCouponStats(
      @McpToolParam(description = "The code, such as WELCOME10.") String code) {
    Coupon coupon = coupons.byCode(code);
    CouponStats stats = reports.stats(coupon.getId());
    return new CouponAnswer(
        CouponDetail.of(coupon, defaults.of(caller.person())),
        "since it was made",
        stats.used(),
        stats.held(),
        stats.released(),
        stats.discounts().stream().map(ToolText::money).toList());
  }

  /**
   * Coupons.
   *
   * @param timeZone the zone of their dates
   * @param count how many there are in all
   * @param coupons this page of them, by code
   * @param nextCursor gets the next page; left out on the last
   */
  public record CouponsAnswer(
      String timeZone, long count, List<CouponDetail> coupons, @Nullable String nextCursor) {}

  /**
   * How a coupon did.
   *
   * @param coupon the coupon
   * @param period the time the figures are for
   * @param used orders that used it
   * @param waitingForPayment orders that hold a use until they are paid
   * @param givenBack uses given back when an order was cancelled or never paid
   * @param tookOff what it took off the orders that used it, one amount per currency
   */
  public record CouponAnswer(
      CouponDetail coupon,
      String period,
      long used,
      long waitingForPayment,
      long givenBack,
      List<String> tookOff) {}

  /**
   * One coupon.
   *
   * @param code what guests type
   * @param description what staff noted about it; left out when nothing
   * @param takesOff what it gives
   * @param validFrom when it starts; left out when it always could be used
   * @param validUntil when it ends; left out when it doesn't
   * @param limits what an order needs or how often it can be used; empty for no limits
   * @param timesUsed how many uses count towards its limit
   * @param archived whether it was taken out of use
   */
  public record CouponDetail(
      String code,
      @Nullable String description,
      String takesOff,
      @Nullable String validFrom,
      @Nullable String validUntil,
      List<String> limits,
      int timesUsed,
      boolean archived) {

    static CouponDetail of(Coupon coupon, Defaults restaurant) {
      CouponTerms terms = coupon.terms();
      return new CouponDetail(
          coupon.getCode(),
          coupon.getDescription().orElse(null),
          takesOff(terms, restaurant),
          time(terms.validFrom(), restaurant),
          time(terms.validUntil(), restaurant),
          limits(terms, coupon.scopes(), restaurant),
          coupon.getUsesCount(),
          coupon.isArchived());
    }

    private static @Nullable String time(@Nullable Instant at, Defaults restaurant) {
      return at == null ? null : ToolText.time(at, restaurant.timeZone());
    }

    private static String takesOff(CouponTerms terms, Defaults restaurant) {
      return switch (terms.type()) {
        case PERCENTAGE ->
            "%s%% off".formatted(terms.percentOff().stripTrailingZeros().toPlainString());
        case FIXED_AMOUNT ->
            "%s off".formatted(ToolText.money(terms.amountOff(), restaurant.currency()));
        case SPEND_X_GET_Y ->
            "%s off when spending %s"
                .formatted(
                    ToolText.money(terms.amountOff(), restaurant.currency()),
                    ToolText.money(terms.minimumSpend(), restaurant.currency()));
        case FREE_ITEM -> "one item free";
      };
    }

    private static List<String> limits(
        CouponTerms terms, CouponScopes scopes, Defaults restaurant) {
      return Stream.of(
              terms.maximumDiscount() == null
                  ? ""
                  : "at most %s off"
                      .formatted(ToolText.money(terms.maximumDiscount(), restaurant.currency())),
              terms.minimumOrder() == null
                  ? ""
                  : "orders from %s"
                      .formatted(ToolText.money(terms.minimumOrder(), restaurant.currency())),
              terms.maxUses() == null ? "" : "%d uses in all".formatted(terms.maxUses()),
              terms.maxUsesPerCustomer() == null
                  ? ""
                  : "%d uses for each guest".formatted(terms.maxUsesPerCustomer()),
              terms.firstOrderOnly() ? "a guest's first order only" : "",
              only(scopes.locations(), "locations"),
              only(scopes.customers(), "guests"),
              only(scopes.items(), "menu items"),
              only(scopes.categories(), "menu categories"))
          .filter(limit -> !limit.isEmpty())
          .toList();
    }

    private static String only(Set<?> chosen, String what) {
      return chosen.isEmpty() ? "" : "only for %d chosen %s".formatted(chosen.size(), what);
    }
  }
}
