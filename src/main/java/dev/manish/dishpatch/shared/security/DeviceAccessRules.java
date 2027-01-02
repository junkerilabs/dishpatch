package dev.manish.dishpatch.shared.security;

import java.util.function.Supplier;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * What a paired device may call with its own token (KAN-362), and what a person may who entered
 * their PIN on it (KAN-363). These lists decide before any other rule, so either is refused every
 * endpoint missing from theirs, a new or a public one included. A PIN is short, so it never opens
 * what the same person reaches with their password: accounts, settings, payouts or guests' details.
 *
 * <p>An endpoint of a location goes here with the variable {@value #LOCATION}, which {@link
 * #atItsLocation} compares with the location the device is paired to.
 */
final class DeviceAccessRules {

  /** The path variable that names a location. */
  static final String LOCATION = "locationId";

  private static final String AT_LOCATION = "/api/v1/locations/{" + LOCATION + "}";

  private static final String ORDER = "/api/v1/orders/{orderId:[0-9a-fA-F-]+}";
  private static final String ORDER_LINE = ORDER + "/lines/{lineId}";

  private static final String TILL_PAYMENTS = ORDER + "/till-payments";
  private static final String READER_PAYMENTS = ORDER + "/reader-payments";
  private static final String CARD_READERS = AT_LOCATION + "/card-readers";

  private static final String ITEM_SOLD_OUT = AT_LOCATION + "/menu-items/{itemId}/sold-out";

  private static final String CHOICE_SOLD_OUT =
      AT_LOCATION + "/modifier-choices/{choiceId}/sold-out";

  private static final String KITCHEN_SETUP = AT_LOCATION + "/kitchen-setup";

  private static final String DINING_SETUP = AT_LOCATION + "/dining-setup";

  private static final String SITTINGS = AT_LOCATION + "/table-sittings";

  private static final String DRAWER = AT_LOCATION + "/drawer-sessions";

  private static final String GIFT_CARDS = AT_LOCATION + "/gift-cards";

  private static final String TICKETS = AT_LOCATION + "/kitchen-tickets";

  private static final String KITCHEN_RECEIPTS = AT_LOCATION + "/kitchen-receipts";

  private static final String CALLER_ID = AT_LOCATION + "/caller-id";

  private static final String CALL = AT_LOCATION + "/calls/{callId}";

  private static final String OTHER_TILL = AT_LOCATION + "/other-till-orders";

  /** Any request by a device. */
  static final RequestMatcher BY_DEVICE = request -> isDevice();

  /** Any request by a person who entered their PIN on a device. */
  static final RequestMatcher BY_PERSON_ON_DEVICE = request -> isPersonOnDevice();

  /**
   * What every device may do: read what it is paired as, its location's name and hours, the menu
   * there, the kitchen's stations and the tables, mark what the location ran out of (KAN-368), and
   * hear of changes to its orders, by id and state only, and of a program there that stopped
   * (KAN-440).
   */
  static final RequestMatcher EVERY_DEVICE =
      byDevice(
          HttpMethod.GET,
          "/api/v1/device",
          AT_LOCATION,
          AT_LOCATION + "/menu",
          KITCHEN_SETUP,
          DINING_SETUP,
          AT_LOCATION + "/order-events",
          AT_LOCATION + "/program-warnings",
          HttpMethod.PUT,
          ITEM_SOLD_OUT,
          CHOICE_SOLD_OUT);

  /** What a kitchen screen also does: work on its location's tickets. */
  static final RequestMatcher KITCHEN =
      byDevice(
          HttpMethod.GET,
          TICKETS,
          TICKETS + "/bumped",
          HttpMethod.PUT,
          TICKETS + "/{orderId}/lines/{lineId}/done",
          TICKETS + "/{orderId}/priority",
          TICKETS + "/{orderId}/place",
          HttpMethod.POST,
          TICKETS + "/{orderId}/start",
          TICKETS + "/{orderId}/bump",
          TICKETS + "/{orderId}/recall",
          TICKETS + "/{orderId}/print");

  /**
   * What a program that brings orders from outside also does (KAN-436), and say that it runs
   * (KAN-440). The one beside a till that is not ours also takes our orders there and says how that
   * went (KAN-439); its handlers refuse the one that reads emails.
   */
  static final RequestMatcher PROGRAM =
      byDevice(
          HttpMethod.PUT,
          AT_LOCATION + "/external-orders/{channel}/{externalId}",
          OTHER_TILL + "/{orderId}",
          HttpMethod.GET,
          OTHER_TILL,
          OTHER_TILL + "/needing-person",
          HttpMethod.POST,
          OTHER_TILL + "/{orderId}/answer",
          "/api/v1/device/check-ins");

  /**
   * What the program that reads order emails also does: ask which places' orders it sends, and hold
   * what it read beside what came in (KAN-443).
   */
  static final RequestMatcher ORDER_READER =
      byDevice(
          HttpMethod.GET,
          AT_LOCATION + "/email-order-sources",
          HttpMethod.POST,
          AT_LOCATION + "/email-order-comparisons");

  /**
   * What a till also does: let people in with their PINs, say who calls the phone line it hears,
   * and send what they pressed at the time clock while it had no connection (KAN-495). A program
   * that is paired as one also says which orders are in the kitchen (KAN-462).
   */
  static final RequestMatcher TILL =
      byDevice(
          HttpMethod.GET,
          "/api/v1/device/staff",
          CALLER_ID,
          KITCHEN_RECEIPTS + "/missing",
          HttpMethod.POST,
          "/api/v1/device/pin-sign-in",
          AT_LOCATION + "/calls",
          "/api/v1/device/time-punches",
          HttpMethod.PUT,
          KITCHEN_RECEIPTS,
          HttpMethod.DELETE,
          KITCHEN_RECEIPTS);

  /**
   * What people do on a till: read its location and menu, take and work its orders, take cash for
   * them and give it back from its drawer, record cards, find a customer to put on an order, see
   * who called, mark what ran out, print and email receipts, ask a manager's approval, clock in and
   * out, and see to the till and the printers. Each handler still checks their role.
   */
  static final RequestMatcher PERSON_ON_DEVICE =
      new AndRequestMatcher(
          BY_PERSON_ON_DEVICE,
          SecurityConfiguration.anyOf(
              HttpMethod.GET,
              AT_LOCATION,
              AT_LOCATION + "/menu",
              AT_LOCATION + "/staff-menu",
              KITCHEN_SETUP,
              DINING_SETUP,
              SITTINGS,
              AT_LOCATION + "/order-events",
              TICKETS,
              TICKETS + "/bumped",
              AT_LOCATION + "/customers/{customerId}/orders",
              AT_LOCATION + "/online-orders",
              AT_LOCATION + "/day-sales",
              "/api/v1/orders",
              "/api/v1/orders/upcoming",
              "/api/v1/orders/status-counts",
              ORDER,
              ORDER + "/rewards",
              ORDER + "/events",
              ORDER + "/refunds",
              AT_LOCATION + "/custom-tenders",
              CALLER_ID,
              CALL,
              CARD_READERS,
              READER_PAYMENTS,
              READER_PAYMENTS + "/{paymentId}",
              AT_LOCATION + "/program-warnings",
              OTHER_TILL + "/needing-person",
              DRAWER + "/current",
              DRAWER + "/last-closed",
              DRAWER + "/{sessionId}",
              AT_LOCATION + "/printers",
              "/api/v1/gift-cards/settings",
              "/api/v1/me/time-clock",
              HttpMethod.PUT,
              CALLER_ID,
              ITEM_SOLD_OUT,
              CHOICE_SOLD_OUT,
              AT_LOCATION + "/removed-offline-orders/{tillOrderId}",
              ORDER + "/staff-discount",
              ORDER_LINE + "/staff-discount",
              ORDER + "/tax-exemption",
              ORDER + "/rewards",
              ORDER + "/coupon",
              ORDER + "/staff-order",
              CALL + "/customer",
              CALL + "/order",
              CALL + "/settled",
              ORDER + "/table",
              ORDER + "/service-charge",
              ORDER + "/taken-out",
              ORDER + "/bill",
              SITTINGS + "/{tableId}",
              TILL_PAYMENTS + "/{paymentId}/tip",
              AT_LOCATION + "/online-orders",
              TICKETS + "/{orderId}/lines/{lineId}/done",
              TICKETS + "/{orderId}/priority",
              TICKETS + "/{orderId}/place",
              HttpMethod.PATCH,
              ORDER + "/status",
              ORDER + "/requested-time",
              HttpMethod.POST,
              ORDER + "/status/undo",
              ORDER + "/course-sends",
              ORDER + "/moved-lines",
              AT_LOCATION + "/staff-orders",
              AT_LOCATION + "/staff-order-quotes",
              AT_LOCATION + "/customer-searches",
              AT_LOCATION + "/call-searches",
              OTHER_TILL + "/{orderId}/answer",
              TICKETS + "/{orderId}/start",
              TICKETS + "/{orderId}/bump",
              TICKETS + "/{orderId}/recall",
              TICKETS + "/{orderId}/print",
              AT_LOCATION + "/orders/{orderId}/print-jobs",
              AT_LOCATION + "/day-sales/print-jobs",
              DRAWER,
              DRAWER + "/current/movements",
              DRAWER + "/{sessionId}/close",
              DRAWER + "/{sessionId}/reopen",
              DRAWER + "/{sessionId}/print-jobs",
              ORDER + "/cash-payments",
              ORDER + "/refunds/quote",
              ORDER + "/cash-refunds",
              ORDER + "/card-machine-payments",
              ORDER + "/card-machine-refunds",
              ORDER + "/delivery-service-payments",
              ORDER + "/delivery-service-refunds",
              ORDER + "/custom-tender-payments",
              ORDER + "/custom-tender-refunds",
              ORDER + "/gift-card-refunds",
              GIFT_CARDS,
              GIFT_CARDS + "/lookup",
              GIFT_CARDS + "/{cardId}/additions",
              GIFT_CARDS + "/{cardId}/payouts",
              GIFT_CARDS + "/{cardId}/print-jobs",
              TILL_PAYMENTS,
              TILL_PAYMENTS + "/quote",
              TILL_PAYMENTS + "/{paymentId}/returns",
              TILL_PAYMENTS + "/{paymentId}/correction",
              READER_PAYMENTS,
              READER_PAYMENTS + "/{paymentId}/again",
              READER_PAYMENTS + "/{paymentId}/cancel",
              CARD_READERS,
              ORDER + "/card-reader-refunds",
              ORDER + "/receipt-emails",
              AT_LOCATION + "/printers/{printerId}/test-print",
              "/api/v1/device/approvals",
              "/api/v1/me/time-clock/punches",
              HttpMethod.DELETE,
              "/api/v1/device",
              SITTINGS + "/{tableId}",
              CARD_READERS + "/{readerId}",
              ORDER + "/staff-discount",
              ORDER_LINE + "/staff-discount",
              ORDER + "/tax-exemption",
              ORDER + "/rewards",
              ORDER + "/coupon"));

  /** Holds only the lists. */
  private DeviceAccessRules() {}

  /**
   * Allows a request that names the device's own location, or none.
   *
   * @param caller the device, or the person on it
   * @param context the request and its path variables
   * @return the decision
   */
  static AuthorizationDecision atItsLocation(
      Supplier<? extends Authentication> caller, RequestAuthorizationContext context) {
    String location = context.getVariables().get(LOCATION);
    return new AuthorizationDecision(
        location == null
            || (caller.get() instanceof JwtAuthenticationToken token
                && location.equalsIgnoreCase(
                    token.getToken().getClaimAsString(AccessTokenIssuer.LOCATION_CLAIM))));
  }

  private static RequestMatcher byDevice(Object... methodsAndPaths) {
    return new AndRequestMatcher(BY_DEVICE, SecurityConfiguration.anyOf(methodsAndPaths));
  }

  private static boolean isDevice() {
    return SecurityContextHolder.getContext().getAuthentication()
            instanceof JwtAuthenticationToken token
        && TokenAudience.DEVICE.isFor(token.getToken());
  }

  private static boolean isPersonOnDevice() {
    return SecurityContextHolder.getContext().getAuthentication()
            instanceof JwtAuthenticationToken token
        && token.getToken().hasClaim(AccessTokenIssuer.DEVICE_CLAIM);
  }
}
