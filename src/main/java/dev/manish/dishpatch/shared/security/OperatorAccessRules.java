package dev.manish.dishpatch.shared.security;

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
 * <p>Left out on purpose, whatever the operator's role: integration secrets and printer brokers,
 * payment accounts and payouts, people's passwords, sign-in factors, roles and locations, saved
 * cards, and exports of a restaurant's guests.
 */
final class OperatorAccessRules {

  /** Any request by an operator working inside a restaurant. */
  static final RequestMatcher BY_OPERATOR = request -> isOperatorInside();

  /** One order, by its id, so the pattern leaves out {@code /orders/analytics}. */
  private static final String ORDER = "/api/v1/orders/{orderId:[0-9a-fA-F-]+}";

  private static final String CUSTOMERS = "/api/v1/admin/customers";

  /** One customer, by their id, so the pattern leaves out the export. */
  private static final String CUSTOMER = CUSTOMERS + "/{customerId:[0-9a-fA-F-]+}";

  private static final String CATEGORIES = "/api/v1/menu/categories";
  private static final String ITEMS = "/api/v1/menu/items";
  private static final String GROUPS = "/api/v1/menu/modifier-groups";

  /** What every operator may do: read, send a receipt again, step up and leave. */
  static final RequestMatcher SUPPORT_REQUESTS =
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
          ORDER,
          ORDER + "/refunds",
          ORDER + "/disputes",
          "/api/v1/refunds",
          "/api/v1/locations/*/disputes",
          HttpMethod.POST,
          ORDER + "/receipt-emails",
          "/api/v1/operator-access/step-up",
          HttpMethod.DELETE,
          "/api/v1/operator-access");

  /** What billing operators and administrators also do. */
  static final RequestMatcher BILLING_REQUESTS =
      byOperator(HttpMethod.POST, ORDER + "/refunds/quote");

  /**
   * Refunds and cancels, which need an authenticator code entered just now and a reason. Every
   * change of an order's status counts, because the status is in the body; the handler lets a
   * billing operator only cancel (KAN-350).
   */
  static final RequestMatcher BILLING_STEP_UP_REQUESTS =
      byOperator(HttpMethod.POST, ORDER + "/refunds", HttpMethod.PATCH, ORDER + "/status");

  /** What administrators also do. */
  static final RequestMatcher ADMIN_REQUESTS =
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

  /**
   * Taking a part of the menu away, which needs an authenticator code entered just now and a
   * reason, although it can be restored (KAN-352).
   */
  static final RequestMatcher ADMIN_STEP_UP_REQUESTS =
      byOperator(
          HttpMethod.POST,
          CATEGORIES + "/*/archive",
          ITEMS + "/*/archive",
          GROUPS + "/*/archive",
          GROUPS + "/*/choices/*/archive");

  /** Requests an operator must give a reason for: those that need a code entered just now. */
  static final RequestMatcher REASON_REQUESTS =
      new OrRequestMatcher(BILLING_STEP_UP_REQUESTS, ADMIN_STEP_UP_REQUESTS);

  /** Requests that show one guest's details, each written to the audit log before it answers. */
  static final RequestMatcher GUEST_DETAIL_REQUESTS = byOperator(HttpMethod.GET, ORDER, CUSTOMER);

  /**
   * Requests that are no reads and change nothing in the restaurant. Signing a picture's upload
   * changes nothing either; showing the picture does.
   */
  static final RequestMatcher HARMLESS_REQUESTS =
      byOperator(
          HttpMethod.POST,
          ORDER + "/refunds/quote",
          ITEMS + "/*/image-uploads",
          "/api/v1/operator-access/step-up",
          HttpMethod.DELETE,
          "/api/v1/operator-access");

  /** Holds only the lists. */
  private OperatorAccessRules() {}

  private static RequestMatcher byOperator(Object... methodsAndPaths) {
    return new AndRequestMatcher(BY_OPERATOR, SecurityConfiguration.anyOf(methodsAndPaths));
  }

  private static boolean isOperatorInside() {
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    return caller instanceof JwtAuthenticationToken token
        && TokenAudience.OPERATOR_ACCESS.isFor(token.getToken());
  }
}
