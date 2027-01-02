package dev.manish.dishpatch.shared.security;

import java.util.Arrays;
import java.util.stream.Stream;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * What a platform operator working inside a restaurant may call there (KAN-349). Their token
 * carries the owner's role, so the handlers let them through; these lists decide instead, before
 * any other rule. An endpoint in none of them is refused, a new one included.
 *
 * <p>Left out on purpose, whatever the operator's role: integration secrets, connecting the owner's
 * existing Stripe account, people's passwords, sign-in factors, roles and the locations they work
 * at, saved cards, and what only the owner may agree to or approve.
 */
final class OperatorAccessRules {

  /** Any request by an operator working inside a restaurant. */
  static final RequestMatcher BY_OPERATOR = request -> isOperatorInside();

  /** One order, by its id, so the pattern leaves out {@code /orders/analytics}. */
  private static final String ORDER = "/api/v1/orders/{orderId:[0-9a-fA-F-]+}";

  private static final String CUSTOMERS = "/api/v1/admin/customers";

  /** One customer, by their id, so the pattern leaves out the export. */
  private static final String CUSTOMER = CUSTOMERS + "/{customerId:[0-9a-fA-F-]+}";

  private static final String LOCATION = "/api/v1/locations/*";
  private static final String ADMIN_LOCATION = "/api/v1/admin/locations/*";
  private static final String ANNOUNCEMENT = ADMIN_LOCATION + "/announcements/*";
  private static final String COUPONS = "/api/v1/coupons";
  private static final String DISCOUNTS = "/api/v1/automatic-discounts";
  private static final String LOYALTY = "/api/v1/loyalty";

  /** One loyalty member, by their user id, so the pattern leaves out the export. */
  private static final String MEMBER = LOYALTY + "/members/{userId:[0-9a-fA-F-]+}";

  private static final String PAYMENTS = ADMIN_LOCATION + "/payments";
  private static final String PRINTERS = LOCATION + "/printers";
  private static final String BRANDING = "/api/v1/admin/branding";
  private static final String SITE_DESIGN = "/api/v1/admin/site-design";

  private static final String CUSTOMER_ACCOUNT = "/api/v1/admin/customer-accounts/*";

  private static final String CATEGORIES = "/api/v1/menu/categories";
  private static final String ITEMS = "/api/v1/menu/items";
  private static final String GROUPS = "/api/v1/menu/modifier-groups";

  /**
   * How an operator sets up and checks a location's printers (KAN-408): they install them for the
   * restaurant, so every operator may. Claiming still takes the code the printer prints.
   */
  private static final RequestMatcher PRINTER_SETUP =
      byOperator(
          HttpMethod.GET,
          PRINTERS,
          PRINTERS + "/*",
          LOCATION + "/printer-settings",
          HttpMethod.PUT,
          LOCATION + "/printer-settings",
          HttpMethod.POST,
          PRINTERS,
          PRINTERS + "/*/claim",
          PRINTERS + "/*/claim-code",
          PRINTERS + "/*/test-print");

  /** What every operator reads, and the little they do besides. */
  private static final RequestMatcher SUPPORT_READS =
      byOperator(
          HttpMethod.GET,
          "/api/v1/admin/locations",
          "/api/v1/admin/locations/*",
          CUSTOMERS,
          CUSTOMER,
          CATEGORIES,
          ITEMS,
          ITEMS + "/*/locations",
          GROUPS,
          GROUPS + "/*/locations",
          "/api/v1/orders",
          "/api/v1/orders/upcoming",
          "/api/v1/orders/status-counts",
          ORDER,
          ORDER + "/fee-split",
          ORDER + "/refunds",
          ORDER + "/disputes",
          ORDER + "/events",
          "/api/v1/refunds",
          LOCATION + "/disputes",
          LOCATION + "/order-events",
          PAYMENTS + "/account",
          HttpMethod.POST,
          ORDER + "/receipt-emails",
          "/api/v1/operator-access/step-up",
          HttpMethod.GET,
          "/api/v1/operator-access",
          HttpMethod.DELETE,
          "/api/v1/operator-access");

  /**
   * What every operator may do: read, follow orders live, send a receipt again, set up printers,
   * step up and leave.
   */
  static final RequestMatcher SUPPORT_REQUESTS = new OrRequestMatcher(SUPPORT_READS, PRINTER_SETUP);

  /**
   * What cuts a printer off until it is set up again, which every operator may do with an
   * authenticator code entered just now and a reason: removing it, or a new broker password.
   */
  static final RequestMatcher SUPPORT_STEP_UP_REQUESTS =
      byOperator(HttpMethod.DELETE, PRINTERS + "/*", HttpMethod.POST, PRINTERS + "/*/broker-login");

  /** The code that opens the restaurant's admin, where each role reaches only its own lists. */
  static final RequestMatcher HANDOVER_REQUESTS =
      byOperator(HttpMethod.POST, "/api/v1/operator-access/handover");

  /** What billing operators and administrators also do, a restaurant's payouts included. */
  static final RequestMatcher BILLING_REQUESTS =
      byOperator(
          HttpMethod.POST,
          ORDER + "/refunds/quote",
          HttpMethod.GET,
          PAYMENTS + "/overview",
          PAYMENTS + "/payouts",
          PAYMENTS + "/payouts/*");

  /**
   * Refunds and cancels, which need an authenticator code entered just now and a reason. Every
   * change of an order's status counts, because the status is in the body; the handler lets a
   * billing operator only cancel (KAN-350).
   */
  static final RequestMatcher BILLING_STEP_UP_REQUESTS =
      byOperator(HttpMethod.POST, ORDER + "/refunds", HttpMethod.PATCH, ORDER + "/status");

  /**
   * Requests that show a customer's account (KAN-355), a loyalty member, or the people who booked a
   * table or wrote to the restaurant, for the admin's pages (KAN-354). The lists of those show
   * whole contact details, so each counts as opening a guest.
   */
  private static final RequestMatcher ADMIN_GUEST_REQUESTS =
      byOperator(
          HttpMethod.GET,
          CUSTOMER_ACCOUNT,
          MEMBER,
          LOCATION + "/reservations",
          LOCATION + "/reservations/*",
          LOCATION + "/contact-messages",
          LOCATION + "/catering-inquiries",
          LOCATION + "/catering-inquiries/*");

  /** What the restaurant's admin reads besides, for an administrator who opened it (KAN-354). */
  private static final RequestMatcher ADMIN_READS =
      new OrRequestMatcher(
          byOperator(prepend(HttpMethod.GET, SecurityConfiguration.PUBLIC_API_READS)),
          byOperator(
              HttpMethod.GET,
              "/api/v1/admin/billing",
              "/api/v1/admin/extras",
              BRANDING,
              "/api/v1/admin/design-requests",
              SITE_DESIGN,
              SITE_DESIGN + "/scripts",
              ADMIN_LOCATION + "/announcements",
              ADMIN_LOCATION + "/catering-settings",
              ADMIN_LOCATION + "/delivery-zones",
              ADMIN_LOCATION + "/maps-config",
              ADMIN_LOCATION + "/printer-broker",
              ADMIN_LOCATION + "/reservation-blocks",
              ADMIN_LOCATION + "/reservation-settings",
              LOCATION + "/email-settings",
              LOCATION + "/fees",
              LOCATION + "/orders/*/print-jobs",
              LOCATION + "/reviews/*",
              COUPONS,
              COUPONS + "/*",
              COUPONS + "/*/stats",
              COUPONS + "/*/uses",
              DISCOUNTS,
              DISCOUNTS + "/*",
              LOYALTY + "/campaigns",
              LOYALTY + "/campaigns/*",
              LOYALTY + "/members",
              MEMBER + "/transactions",
              LOYALTY + "/redemptions",
              LOYALTY + "/rewards",
              LOYALTY + "/rewards/*",
              LOYALTY + "/settings",
              LOYALTY + "/stats",
              LOYALTY + "/tiers",
              LOYALTY + "/tiers/*",
              LOYALTY + "/transactions",
              "/api/v1/orders/analytics",
              "/api/v1/orders/analytics/summary"));

  /**
   * What an administrator changes in the restaurant besides orders and menu: its admin's pages
   * (KAN-354), and its guests' accounts and points (KAN-355). The website and the loyalty program
   * have lists of their own, and every operator sets up printers.
   */
  private static final RequestMatcher ADMIN_CHANGES =
      byOperator(
          HttpMethod.POST,
          CUSTOMER_ACCOUNT + "/password-reset",
          LOYALTY + "/members/*/adjustments",
          ADMIN_LOCATION + "/announcements",
          ANNOUNCEMENT + "/image-uploads",
          ADMIN_LOCATION + "/closure",
          ADMIN_LOCATION + "/delivery-zones",
          ADMIN_LOCATION + "/geocode",
          ADMIN_LOCATION + "/image-uploads",
          ADMIN_LOCATION + "/reservation-blocks",
          LOCATION + "/orders/*/print-jobs",
          LOCATION + "/phone-reservations",
          COUPONS,
          COUPONS + "/*/restore",
          DISCOUNTS,
          DISCOUNTS + "/*/restore",
          HttpMethod.PUT,
          ADMIN_LOCATION,
          ANNOUNCEMENT,
          ANNOUNCEMENT + "/image",
          ADMIN_LOCATION + "/catering-settings",
          ADMIN_LOCATION + "/delivery-zones/*",
          ADMIN_LOCATION + "/hours",
          ADMIN_LOCATION + "/image",
          ADMIN_LOCATION + "/reservation-settings",
          ADMIN_LOCATION + "/special-hours/*",
          LOCATION + "/email-settings",
          LOCATION + "/reservations/*",
          COUPONS + "/*",
          DISCOUNTS + "/*",
          HttpMethod.PATCH,
          CUSTOMER_ACCOUNT,
          LOCATION + "/catering-inquiries/*/status",
          LOCATION + "/reservations/*/status",
          LOCATION + "/reviews/*",
          HttpMethod.DELETE,
          ADMIN_LOCATION + "/closure",
          ADMIN_LOCATION + "/image",
          ADMIN_LOCATION + "/special-hours/*");

  /**
   * What an administrator changes on the website (KAN-407): the owner's own content and branding.
   * Its look, sections, HTML blocks and scripts are changed in the console.
   */
  private static final RequestMatcher WEBSITE_CHANGES =
      byOperator(
          HttpMethod.PUT,
          BRANDING,
          BRANDING + "/logo",
          SITE_DESIGN + "/draft",
          HttpMethod.POST,
          BRANDING + "/logo-uploads",
          SITE_DESIGN + "/image-uploads",
          SITE_DESIGN + "/images",
          SITE_DESIGN + "/preview-links",
          SITE_DESIGN + "/publish");

  /** What an administrator changes in the loyalty program (KAN-407). */
  private static final RequestMatcher LOYALTY_CHANGES =
      byOperator(
          HttpMethod.PUT,
          LOYALTY + "/settings",
          LOYALTY + "/campaigns/*",
          LOYALTY + "/rewards/*",
          LOYALTY + "/tiers/*",
          MEMBER + "/tier-override",
          HttpMethod.POST,
          LOYALTY + "/campaigns",
          LOYALTY + "/campaigns/*/restore",
          LOYALTY + "/rewards",
          LOYALTY + "/rewards/*/restore",
          LOYALTY + "/tiers",
          HttpMethod.DELETE,
          MEMBER + "/tier-override");

  /** What administrators also do with orders and the menu. */
  private static final RequestMatcher ORDER_AND_MENU_CHANGES =
      byOperator(
          HttpMethod.PATCH,
          ORDER + "/requested-time",
          CATEGORIES + "/*",
          ITEMS + "/*",
          GROUPS + "/*",
          GROUPS + "/*/choices/*",
          HttpMethod.POST,
          CATEGORIES,
          CATEGORIES + "/*/restore",
          ITEMS,
          ITEMS + "/*/restore",
          ITEMS + "/*/image-uploads",
          GROUPS,
          GROUPS + "/*/restore",
          GROUPS + "/*/choices",
          HttpMethod.PUT,
          CATEGORIES + "/order",
          CATEGORIES + "/*/catering",
          ITEMS + "/order",
          ITEMS + "/*/availability",
          ITEMS + "/*/image",
          ITEMS + "/*/catering",
          ITEMS + "/*/modifier-groups",
          ITEMS + "/*/locations/*",
          GROUPS + "/*/choices/*/locations/*",
          HttpMethod.DELETE,
          ITEMS + "/*/locations/*",
          GROUPS + "/*/choices/*/locations/*");

  /** What administrators also do. */
  static final RequestMatcher ADMIN_REQUESTS =
      new OrRequestMatcher(
          ORDER_AND_MENU_CHANGES,
          ADMIN_GUEST_REQUESTS,
          ADMIN_READS,
          ADMIN_CHANGES,
          WEBSITE_CHANGES,
          LOYALTY_CHANGES);

  /** Files with many guests' details, or with what each of them did (KAN-409). */
  private static final RequestMatcher GUEST_EXPORTS =
      byOperator(
          HttpMethod.GET,
          CUSTOMERS + "/export",
          COUPONS + "/*/uses/export",
          LOYALTY + "/members/export",
          LOYALTY + "/redemptions/export",
          LOYALTY + "/transactions/export");

  /**
   * Taking something away, which needs an authenticator code entered just now and a reason: a part
   * of the menu or a coupon, although they can be restored (KAN-352), an announcement, a delivery
   * zone, a block on bookings or a review (KAN-354), a customer's account (KAN-355), or a part of
   * the loyalty program (KAN-407). So does moving a location's printers to another broker, which
   * cuts them off until they are set up again (KAN-408).
   */
  private static final RequestMatcher REMOVALS =
      byOperator(
          HttpMethod.DELETE,
          CUSTOMER_ACCOUNT,
          ANNOUNCEMENT,
          ADMIN_LOCATION + "/delivery-zones/*",
          ADMIN_LOCATION + "/reservation-blocks/*",
          ADMIN_LOCATION + "/printer-broker",
          LOCATION + "/reviews/*",
          LOYALTY + "/campaigns/*",
          LOYALTY + "/rewards/*",
          LOYALTY + "/tiers/*",
          HttpMethod.PUT,
          ADMIN_LOCATION + "/printer-broker",
          HttpMethod.POST,
          COUPONS + "/*/archive",
          DISCOUNTS + "/*/archive",
          CATEGORIES + "/*/archive",
          ITEMS + "/*/archive",
          GROUPS + "/*/archive",
          GROUPS + "/*/choices/*/archive");

  /** Starting or continuing Stripe setup, where the bank account for payouts is entered. */
  private static final RequestMatcher PAYMENT_SETUP =
      byOperator(HttpMethod.POST, PAYMENTS + "/onboarding");

  /** What administrators do only with a code entered just now and a reason. */
  static final RequestMatcher ADMIN_STEP_UP_REQUESTS =
      new OrRequestMatcher(REMOVALS, GUEST_EXPORTS, PAYMENT_SETUP);

  /** Requests an operator must give a reason for: those that need a code entered just now. */
  static final RequestMatcher REASON_REQUESTS =
      new OrRequestMatcher(
          SUPPORT_STEP_UP_REQUESTS, BILLING_STEP_UP_REQUESTS, ADMIN_STEP_UP_REQUESTS);

  /**
   * Requests that show a guest's details, or export many guests', each written to the audit log
   * before it answers.
   */
  static final RequestMatcher GUEST_DETAIL_REQUESTS =
      new OrRequestMatcher(
          byOperator(HttpMethod.GET, ORDER, CUSTOMER), ADMIN_GUEST_REQUESTS, GUEST_EXPORTS);

  /**
   * Requests that are no reads and change nothing in the restaurant. Signing a picture's upload
   * changes nothing either; showing the picture does.
   */
  static final RequestMatcher HARMLESS_REQUESTS =
      byOperator(
          HttpMethod.POST,
          ORDER + "/refunds/quote",
          ITEMS + "/*/image-uploads",
          ADMIN_LOCATION + "/image-uploads",
          ANNOUNCEMENT + "/image-uploads",
          BRANDING + "/logo-uploads",
          SITE_DESIGN + "/image-uploads",
          SITE_DESIGN + "/images",
          SITE_DESIGN + "/preview-links",
          "/api/v1/operator-access/handover",
          "/api/v1/operator-access/step-up",
          HttpMethod.DELETE,
          "/api/v1/operator-access");

  /** Holds only the lists. */
  private OperatorAccessRules() {}

  private static RequestMatcher byOperator(Object... methodsAndPaths) {
    return new AndRequestMatcher(BY_OPERATOR, SecurityConfiguration.anyOf(methodsAndPaths));
  }

  private static Object[] prepend(HttpMethod method, String[] paths) {
    return Stream.concat(Stream.of(method), Arrays.stream(paths)).toArray();
  }

  private static boolean isOperatorInside() {
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    return caller instanceof JwtAuthenticationToken token
        && TokenAudience.OPERATOR_ACCESS.isFor(token.getToken());
  }
}
