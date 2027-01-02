package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import dev.manish.dishpatch.identity.domain.Device;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorAccessSession;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.DeviceRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorAccessSessionRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.marketing.domain.EmailKind;
import dev.manish.dishpatch.platform.domain.Extra;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.tenancy.TenancyErrorCode;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.password.CompromisedPasswordChecker;
import org.springframework.security.authentication.password.CompromisedPasswordDecision;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Every API endpoint called by every kind of caller, with the expected answer: let through to the
 * handler, or refused with 401 or 403 (KAN-68).
 *
 * <p>"Let through" means the security rules passed. The handler may still refuse the request, for
 * example wrong credentials or a user the token names but the database lacks, so the test tells the
 * two apart by the problem's code: only the security codes in {@link #SECURITY_REFUSALS} count as
 * refused.
 *
 * <p>Spring binds and validates a request body before method security runs, so a caller without the
 * role who sends an invalid body gets 400, not 403. Every endpoint that takes a body therefore gets
 * a sample body that passes validation, and a caller who is let through must not get any of the
 * {@link #REQUEST_PROBLEMS}. That way a refusal can only come from the security rules, and a pass
 * can't be a validation error in disguise.
 *
 * <p>A new endpoint must be added to {@link #MATRIX}, with a sample body when it takes one; {@link
 * #matrix_listsEveryEndpoint()} and {@link #matrix_givesEveryBodyEndpointSampleBody()} fail the
 * build until it is.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuthorizationMatrixIT {

  /**
   * Who calls. Staff, managers and owners sign in with staff tokens, customers with customer ones.
   */
  enum Caller {
    ANONYMOUS,
    CUSTOMER,
    /**
     * A customer who has not confirmed their email (KAN-241): everywhere a customer goes except
     * saved addresses, loyalty and placing an order.
     */
    UNVERIFIED_CUSTOMER,
    STAFF,
    MANAGER,
    OWNER,
    /** Operators by role (KAN-242), each with a code entered just now. */
    OPERATOR_SUPPORT,
    OPERATOR_BILLING,
    OPERATOR_ADMIN,
    /** An administrator whose last authenticator code is older than the step-up window. */
    OPERATOR_ADMIN_OLD_CODE,
    /** An operator after the password and before the second step (KAN-199). */
    OPERATOR_PASSWORD_STEP
  }

  /** Every fully signed-in operator, whatever their role. */
  private static final Set<Caller> SIGNED_IN_OPERATORS =
      EnumSet.of(
          Caller.OPERATOR_SUPPORT,
          Caller.OPERATOR_BILLING,
          Caller.OPERATOR_ADMIN,
          Caller.OPERATOR_ADMIN_OLD_CODE);

  /** Anyone signed in to the tenant, or no one. An operator token is for platform routes only. */
  private static final Set<Caller> PUBLIC = EnumSet.complementOf(EnumSet.copyOf(operatorCallers()));

  private static final Set<Caller> TENANT_ACCOUNTS =
      EnumSet.of(
          Caller.CUSTOMER, Caller.UNVERIFIED_CUSTOMER, Caller.STAFF, Caller.MANAGER, Caller.OWNER);

  /** The times of a shift. */
  private static final String SAMPLE_SHIFT =
      """
      {"clockedInAt":"2026-12-30T14:00:00Z","clockedOutAt":"2026-12-30T22:00:00Z","breaks":[]}
      """;

  /** An order that passes validation, for an item no tenant has. */
  private static final String SAMPLE_ORDER =
      """
      {"fulfillment":"PICKUP","paymentMethod":"ONLINE","lines":[{"itemId":"%s","quantity":1}]}\
      """
          .formatted(UUID.randomUUID());

  /** A pickup cart that passes validation, for an item no tenant has. */
  private static final String SAMPLE_LOOK =
      json(
          "theme", "SMOKE",
          "header", "CENTERED",
          "top", "SILENT_VIDEO",
          "footer", "COLUMNS",
          "menu", "PHOTO_GRID");

  /** Home page sections that pass validation. */
  private static final String SAMPLE_SECTION_ORDER =
      """
      {"sections": [{"type": "REVIEWS", "enabled": true}]}
      """;

  /** An HTML block that passes validation. */
  private static final String SAMPLE_HTML_BLOCK =
      json("name", "News", "width", "PAGE_COLUMN", "html", "<p>Hello</p>");

  /** A custom script that passes validation. */
  private static final String SAMPLE_SCRIPT =
      """
      {"name": "Pixel", "purpose": "Counts visits", "code": "<script>x()</script>",
       "placement": "HEAD", "pages": ["HOME"], "enabled": true, "reason": "Asked for"}
      """;

  private static final String SAMPLE_CART =
      """
      {"fulfillment":"PICKUP","lines":[{"itemId":"%s","quantity":1}]}\
      """
          .formatted(UUID.randomUUID());

  /** The smallest body that marks an item or a choice sold out. */
  private static final String SAMPLE_SOLD_OUT = "{\"soldOut\":true}";

  /** The body that marks a line of a kitchen ticket. */
  private static final String SAMPLE_DONE = "{\"done\":true}";

  /** An order that was made somewhere else. */
  private static final String SAMPLE_EXTERNAL_ORDER =
      """
      {"revision": 1, "number": "4F2A", "placedAt": "2026-12-19T17:00:00Z", "paid": true,
       "fulfillment": "PICKUP", "total": "10.00",
       "lines": [{"name": "Naan", "quantity": 1, "unitPrice": "10.00"}]}
      """;

  /** Whether a ticket comes first. */
  private static final String SAMPLE_PRIORITY = "{\"priority\":true}";

  /** A kitchen without stations. */
  private static final String SAMPLE_KITCHEN =
      "{\"lateYellowMinutes\":10,\"lateRedMinutes\":20,\"stations\":[]}";

  /** Managers and owners: everyone who runs a location. */
  private static final Set<Caller> MANAGERS = EnumSet.of(Caller.MANAGER, Caller.OWNER);

  private static final Set<Caller> OWNERS = EnumSet.of(Caller.OWNER);

  /** Customers with a confirmed email, who may save addresses and use loyalty (KAN-241). */
  private static final Set<Caller> CUSTOMERS = EnumSet.of(Caller.CUSTOMER);

  /** Reading the platform: every operator role (KAN-242). */
  private static final Set<Caller> OPERATORS = SIGNED_IN_OPERATORS;

  /** Changing plans, fees and processing rates: billing operators and administrators. */
  private static final Set<Caller> BILLING_OPERATORS =
      EnumSet.of(Caller.OPERATOR_BILLING, Caller.OPERATOR_ADMIN, Caller.OPERATOR_ADMIN_OLD_CODE);

  /** Changing tenants and their members: administrators. */
  private static final Set<Caller> ADMIN_OPERATORS =
      EnumSet.of(Caller.OPERATOR_ADMIN, Caller.OPERATOR_ADMIN_OLD_CODE);

  /** Sensitive actions: administrators who entered a code within the step-up window. */
  private static final Set<Caller> STEPPED_UP_ADMINS = EnumSet.of(Caller.OPERATOR_ADMIN);

  /** Every operator role, with a code entered within the step-up window. */
  private static final Set<Caller> STEPPED_UP_OPERATORS =
      EnumSet.of(Caller.OPERATOR_SUPPORT, Caller.OPERATOR_BILLING, Caller.OPERATOR_ADMIN);

  private static final String CHOICE_AT_LOCATION =
      "/api/v1/menu/modifier-groups/{groupId}/choices/{choiceId}/locations/{locationId}";

  /**
   * What every operator reaches while working inside a tenant (KAN-349). Their token carries the
   * owner's role, so everything else must be refused by name: a new endpoint stays closed to them
   * until it is listed here and in {@link OperatorAccessRules}.
   */
  private static final Set<String> INSIDE_AS_SUPPORT =
      Set.of(
          "GET /api/v1/admin/locations",
          "GET /api/v1/admin/locations/{locationId}",
          "GET /api/v1/admin/customers",
          "GET /api/v1/admin/customers/{customerId}",
          "GET /api/v1/menu/categories",
          "GET /api/v1/menu/items",
          "GET /api/v1/menu/items/{itemId}/locations",
          "GET /api/v1/menu/modifier-groups",
          "GET /api/v1/menu/modifier-groups/{groupId}/locations",
          "GET /api/v1/orders",
          "GET /api/v1/orders/upcoming",
          "GET /api/v1/orders/status-counts",
          "GET /api/v1/orders/{orderId}/fee-split",
          "GET /api/v1/orders/{orderId}",
          "GET /api/v1/orders/{orderId}/refunds",
          "GET /api/v1/orders/{orderId}/disputes",
          "GET /api/v1/orders/{orderId}/events",
          "GET /api/v1/refunds",
          "GET /api/v1/locations/{locationId}/disputes",
          "GET /api/v1/locations/{locationId}/order-events",
          "GET /api/v1/admin/locations/{locationId}/payments/account",
          "POST /api/v1/orders/{orderId}/receipt-emails",
          "POST /api/v1/operator-access/handover",
          "POST /api/v1/operator-access/step-up",
          "GET /api/v1/operator-access",
          "DELETE /api/v1/operator-access",
          // Every operator sets up printers (KAN-408).
          "GET /api/v1/locations/{locationId}/printer-settings",
          "PUT /api/v1/locations/{locationId}/printer-settings",
          "GET /api/v1/locations/{locationId}/printers",
          "POST /api/v1/locations/{locationId}/printers",
          "GET /api/v1/locations/{locationId}/printers/{printerId}",
          "DELETE /api/v1/locations/{locationId}/printers/{printerId}",
          "POST /api/v1/locations/{locationId}/printers/{printerId}/broker-login",
          "POST /api/v1/locations/{locationId}/printers/{printerId}/claim",
          "POST /api/v1/locations/{locationId}/printers/{printerId}/claim-code",
          "POST /api/v1/locations/{locationId}/printers/{printerId}/test-print");

  /**
   * What a billing operator also reaches (KAN-350). They may cancel an order but not move it on, as
   * the matrix's sample body does; {@code OperatorOrderE2eIT} proves the cancel.
   */
  private static final Set<String> INSIDE_AS_BILLING =
      union(
          INSIDE_AS_SUPPORT,
          Set.of(
              "GET /api/v1/admin/locations/{locationId}/payments/overview",
              "GET /api/v1/admin/locations/{locationId}/payments/payouts",
              "GET /api/v1/admin/locations/{locationId}/payments/payouts/{payoutId}",
              "POST /api/v1/orders/{orderId}/refunds",
              "POST /api/v1/orders/{orderId}/refunds/quote"));

  /**
   * What each kind of paired device reaches (KAN-362), and only at its own location. Everything
   * else is refused by name, the public endpoints included: a new endpoint stays closed to devices
   * until it is listed here and in {@link DeviceAccessRules}.
   */
  private static final Set<String> AS_ANY_DEVICE =
      Set.of(
          "GET /api/v1/device",
          "GET /api/v1/locations/{locationId}",
          "GET /api/v1/locations/{locationId}/menu",
          "GET /api/v1/locations/{locationId}/kitchen-setup",
          "GET /api/v1/locations/{locationId}/dining-setup",
          "GET /api/v1/locations/{locationId}/order-events",
          "GET /api/v1/locations/{locationId}/program-warnings",
          "PUT /api/v1/locations/{locationId}/menu-items/{itemId}/sold-out",
          "PUT /api/v1/locations/{locationId}/modifier-choices/{choiceId}/sold-out");

  /** What the program beside a till that is not ours reaches to take our orders there (KAN-439). */
  private static final Set<String> FOR_THE_OTHER_TILL =
      Set.of(
          "POST /api/v1/device/check-ins",
          "GET /api/v1/locations/{locationId}/other-till-orders",
          "PUT /api/v1/locations/{locationId}/other-till-orders/{orderId}",
          "GET /api/v1/locations/{locationId}/other-till-orders/needing-person",
          "POST /api/v1/locations/{locationId}/other-till-orders/{orderId}/answer");

  /**
   * What a kitchen screen also reaches. {@code KitchenTicketsE2eIT} proves that none of it says how
   * to reach a guest (KAN-383); add what is new there too.
   */
  private static final Set<String> AS_KITCHEN_SCREEN =
      union(
          AS_ANY_DEVICE,
          Set.of(
              "GET /api/v1/locations/{locationId}/kitchen-tickets",
              "GET /api/v1/locations/{locationId}/kitchen-tickets/bumped",
              "PUT /api/v1/locations/{locationId}/kitchen-tickets/{orderId}/lines/{lineId}/done",
              "PUT /api/v1/locations/{locationId}/kitchen-tickets/{orderId}/priority",
              "PUT /api/v1/locations/{locationId}/kitchen-tickets/{orderId}/place",
              "POST /api/v1/locations/{locationId}/kitchen-tickets/{orderId}/print",
              "POST /api/v1/locations/{locationId}/kitchen-tickets/{orderId}/start",
              "POST /api/v1/locations/{locationId}/kitchen-tickets/{orderId}/bump",
              "POST /api/v1/locations/{locationId}/kitchen-tickets/{orderId}/recall"));

  private static final Set<String> AS_TILL =
      union(
          union(AS_ANY_DEVICE, FOR_THE_OTHER_TILL),
          Set.of(
              "GET /api/v1/device/staff",
              "POST /api/v1/device/pin-sign-in",
              "POST /api/v1/device/time-punches",
              "PUT /api/v1/locations/{locationId}/external-orders/{channel}/{externalId}",
              "PUT /api/v1/locations/{locationId}/kitchen-receipts",
              "DELETE /api/v1/locations/{locationId}/kitchen-receipts",
              "GET /api/v1/locations/{locationId}/caller-id",
              "POST /api/v1/locations/{locationId}/calls",
              "GET /api/v1/locations/{locationId}/kitchen-receipts/missing"));

  /** What a program that reads order emails reaches (KAN-433): it sends orders and reads none. */
  private static final Set<String> AS_ORDER_READER =
      Set.of(
          "GET /api/v1/device",
          "POST /api/v1/device/check-ins",
          "GET /api/v1/locations/{locationId}/email-order-sources",
          "POST /api/v1/locations/{locationId}/email-order-comparisons",
          "GET /api/v1/locations/{locationId}",
          "GET /api/v1/locations/{locationId}/menu",
          "PUT /api/v1/locations/{locationId}/external-orders/{channel}/{externalId}");

  private static final Set<String> AS_TILL_LINK =
      union(
          FOR_THE_OTHER_TILL,
          Set.of(
              "GET /api/v1/device",
              "GET /api/v1/locations/{locationId}",
              "GET /api/v1/locations/{locationId}/menu",
              "PUT /api/v1/locations/{locationId}/external-orders/{channel}/{externalId}"));

  /**
   * What a person reaches with the token they got for their PIN on a till (KAN-363), at the till's
   * location and whatever their role: an owner's PIN opens no more than another's.
   */
  private static final Set<String> WITH_PIN =
      Set.of(
          "GET /api/v1/locations/{locationId}",
          "GET /api/v1/locations/{locationId}/menu",
          "GET /api/v1/locations/{locationId}/staff-menu",
          "GET /api/v1/locations/{locationId}/kitchen-setup",
          "GET /api/v1/locations/{locationId}/dining-setup",
          "PUT /api/v1/orders/{orderId}/table",
          "POST /api/v1/orders/{orderId}/course-sends",
          "POST /api/v1/orders/{orderId}/moved-lines",
          "PUT /api/v1/orders/{orderId}/service-charge",
          "PUT /api/v1/orders/{orderId}/taken-out",
          "PUT /api/v1/orders/{orderId}/bill",
          "GET /api/v1/locations/{locationId}/table-sittings",
          "PUT /api/v1/locations/{locationId}/table-sittings/{tableId}",
          "DELETE /api/v1/locations/{locationId}/table-sittings/{tableId}",
          "POST /api/v1/locations/{locationId}/staff-orders",
          "POST /api/v1/locations/{locationId}/staff-order-quotes",
          "PUT /api/v1/locations/{locationId}/removed-offline-orders/{tillOrderId}",
          "PUT /api/v1/locations/{locationId}/menu-items/{itemId}/sold-out",
          "PUT /api/v1/locations/{locationId}/modifier-choices/{choiceId}/sold-out",
          "GET /api/v1/locations/{locationId}/order-events",
          "GET /api/v1/locations/{locationId}/program-warnings",
          "GET /api/v1/locations/{locationId}/other-till-orders/needing-person",
          "POST /api/v1/locations/{locationId}/other-till-orders/{orderId}/answer",
          "GET /api/v1/locations/{locationId}/kitchen-tickets",
          "GET /api/v1/locations/{locationId}/kitchen-tickets/bumped",
          "PUT /api/v1/locations/{locationId}/kitchen-tickets/{orderId}/lines/{lineId}/done",
          "PUT /api/v1/locations/{locationId}/kitchen-tickets/{orderId}/priority",
          "PUT /api/v1/locations/{locationId}/kitchen-tickets/{orderId}/place",
          "POST /api/v1/locations/{locationId}/kitchen-tickets/{orderId}/print",
          "POST /api/v1/locations/{locationId}/kitchen-tickets/{orderId}/start",
          "POST /api/v1/locations/{locationId}/kitchen-tickets/{orderId}/bump",
          "POST /api/v1/locations/{locationId}/kitchen-tickets/{orderId}/recall",
          "GET /api/v1/orders",
          "GET /api/v1/orders/upcoming",
          "GET /api/v1/orders/status-counts",
          "GET /api/v1/orders/{orderId}",
          "GET /api/v1/orders/{orderId}/events",
          "GET /api/v1/orders/{orderId}/refunds",
          "POST /api/v1/orders/{orderId}/refunds/quote",
          "PUT /api/v1/orders/{orderId}/staff-discount",
          "DELETE /api/v1/orders/{orderId}/staff-discount",
          "PUT /api/v1/orders/{orderId}/lines/{lineId}/staff-discount",
          "DELETE /api/v1/orders/{orderId}/lines/{lineId}/staff-discount",
          "PUT /api/v1/orders/{orderId}/tax-exemption",
          "DELETE /api/v1/orders/{orderId}/tax-exemption",
          "GET /api/v1/orders/{orderId}/rewards",
          "PUT /api/v1/orders/{orderId}/rewards",
          "DELETE /api/v1/orders/{orderId}/rewards",
          "PUT /api/v1/orders/{orderId}/coupon",
          "DELETE /api/v1/orders/{orderId}/coupon",
          "POST /api/v1/orders/{orderId}/till-payments",
          "POST /api/v1/orders/{orderId}/till-payments/quote",
          "PUT /api/v1/orders/{orderId}/till-payments/{paymentId}/tip",
          "POST /api/v1/orders/{orderId}/till-payments/{paymentId}/returns",
          "POST /api/v1/orders/{orderId}/till-payments/{paymentId}/correction",
          "POST /api/v1/orders/{orderId}/cash-payments",
          "POST /api/v1/orders/{orderId}/cash-refunds",
          "POST /api/v1/orders/{orderId}/card-machine-payments",
          "POST /api/v1/orders/{orderId}/card-machine-refunds",
          "POST /api/v1/orders/{orderId}/delivery-service-payments",
          "POST /api/v1/orders/{orderId}/delivery-service-refunds",
          "GET /api/v1/locations/{locationId}/custom-tenders",
          "POST /api/v1/orders/{orderId}/custom-tender-payments",
          "POST /api/v1/orders/{orderId}/custom-tender-refunds",
          "POST /api/v1/orders/{orderId}/gift-card-refunds",
          "GET /api/v1/gift-cards/settings",
          "POST /api/v1/locations/{locationId}/gift-cards",
          "POST /api/v1/locations/{locationId}/gift-cards/lookup",
          "POST /api/v1/locations/{locationId}/gift-cards/{cardId}/additions",
          "POST /api/v1/locations/{locationId}/gift-cards/{cardId}/payouts",
          "POST /api/v1/locations/{locationId}/gift-cards/{cardId}/print-jobs",
          "GET /api/v1/locations/{locationId}/card-readers",
          "POST /api/v1/locations/{locationId}/card-readers",
          "DELETE /api/v1/locations/{locationId}/card-readers/{readerId}",
          "GET /api/v1/orders/{orderId}/reader-payments",
          "POST /api/v1/orders/{orderId}/reader-payments",
          "GET /api/v1/orders/{orderId}/reader-payments/{paymentId}",
          "POST /api/v1/orders/{orderId}/reader-payments/{paymentId}/again",
          "POST /api/v1/orders/{orderId}/reader-payments/{paymentId}/cancel",
          "POST /api/v1/orders/{orderId}/card-reader-refunds",
          "PUT /api/v1/orders/{orderId}/staff-order",
          "POST /api/v1/locations/{locationId}/customer-searches",
          "GET /api/v1/locations/{locationId}/caller-id",
          "PUT /api/v1/locations/{locationId}/caller-id",
          "POST /api/v1/locations/{locationId}/call-searches",
          "GET /api/v1/locations/{locationId}/calls/{callId}",
          "PUT /api/v1/locations/{locationId}/calls/{callId}/customer",
          "PUT /api/v1/locations/{locationId}/calls/{callId}/order",
          "PUT /api/v1/locations/{locationId}/calls/{callId}/settled",
          "GET /api/v1/locations/{locationId}/day-sales",
          "POST /api/v1/locations/{locationId}/day-sales/print-jobs",
          "GET /api/v1/locations/{locationId}/online-orders",
          "PUT /api/v1/locations/{locationId}/online-orders",
          "GET /api/v1/locations/{locationId}/customers/{customerId}/orders",
          "GET /api/v1/locations/{locationId}/drawer-sessions/current",
          "POST /api/v1/locations/{locationId}/drawer-sessions",
          "POST /api/v1/locations/{locationId}/drawer-sessions/current/movements",
          "GET /api/v1/locations/{locationId}/drawer-sessions/{sessionId}",
          "POST /api/v1/locations/{locationId}/drawer-sessions/{sessionId}/close",
          "POST /api/v1/locations/{locationId}/drawer-sessions/{sessionId}/reopen",
          "GET /api/v1/locations/{locationId}/drawer-sessions/last-closed",
          "POST /api/v1/locations/{locationId}/drawer-sessions/{sessionId}/print-jobs",
          "PATCH /api/v1/orders/{orderId}/status",
          "POST /api/v1/orders/{orderId}/status/undo",
          "PATCH /api/v1/orders/{orderId}/requested-time",
          "POST /api/v1/locations/{locationId}/orders/{orderId}/print-jobs",
          "GET /api/v1/locations/{locationId}/printers",
          "POST /api/v1/locations/{locationId}/printers/{printerId}/test-print",
          "POST /api/v1/orders/{orderId}/receipt-emails",
          "DELETE /api/v1/device",
          "POST /api/v1/device/approvals",
          "GET /api/v1/me/time-clock",
          "POST /api/v1/me/time-clock/punches");

  private static final String CUSTOMER_ACCOUNT = "/api/v1/admin/customer-accounts/{userId}";

  /**
   * What an administrator reaches besides, for the restaurant's admin (KAN-354) and its guests
   * (KAN-355).
   */
  private static final Set<String> INSIDE_THE_ADMIN =
      Set.of(
          "GET " + CUSTOMER_ACCOUNT,
          "PATCH " + CUSTOMER_ACCOUNT,
          "DELETE " + CUSTOMER_ACCOUNT,
          "POST " + CUSTOMER_ACCOUNT + "/password-reset",
          "POST /api/v1/loyalty/members/{userId}/adjustments",
          "GET /api/v1/admin/automatic-emails",
          "PUT /api/v1/admin/automatic-emails/{kind}",
          "POST /api/v1/admin/automatic-emails/{kind}/preview",
          "GET /api/v1/admin/billing",
          "GET /api/v1/admin/extras",
          "GET /api/v1/admin/branding",
          "GET /api/v1/admin/design-requests",
          "PUT /api/v1/admin/locations/{locationId}",
          "GET /api/v1/admin/locations/{locationId}/announcements",
          "POST /api/v1/admin/locations/{locationId}/announcements",
          "DELETE /api/v1/admin/locations/{locationId}/announcements/{announcementId}",
          "PUT /api/v1/admin/locations/{locationId}/announcements/{announcementId}",
          "PUT /api/v1/admin/locations/{locationId}/announcements/{announcementId}/image",
          "POST /api/v1/admin/locations/{locationId}/announcements/{announcementId}/image-uploads",
          "GET /api/v1/admin/locations/{locationId}/catering-settings",
          "PUT /api/v1/admin/locations/{locationId}/catering-settings",
          "DELETE /api/v1/admin/locations/{locationId}/closure",
          "POST /api/v1/admin/locations/{locationId}/closure",
          "GET /api/v1/admin/locations/{locationId}/delivery-zones",
          "POST /api/v1/admin/locations/{locationId}/delivery-zones",
          "DELETE /api/v1/admin/locations/{locationId}/delivery-zones/{zoneId}",
          "PUT /api/v1/admin/locations/{locationId}/delivery-zones/{zoneId}",
          "POST /api/v1/admin/locations/{locationId}/geocode",
          "PUT /api/v1/admin/locations/{locationId}/hours",
          "DELETE /api/v1/admin/locations/{locationId}/image",
          "PUT /api/v1/admin/locations/{locationId}/image",
          "POST /api/v1/admin/locations/{locationId}/image-uploads",
          "GET /api/v1/admin/locations/{locationId}/maps-config",
          "GET /api/v1/admin/locations/{locationId}/reservation-blocks",
          "POST /api/v1/admin/locations/{locationId}/reservation-blocks",
          "DELETE /api/v1/admin/locations/{locationId}/reservation-blocks/{blockId}",
          "GET /api/v1/admin/locations/{locationId}/reservation-settings",
          "PUT /api/v1/admin/locations/{locationId}/reservation-settings",
          "DELETE /api/v1/admin/locations/{locationId}/special-hours/{date}",
          "PUT /api/v1/admin/locations/{locationId}/special-hours/{date}",
          "GET /api/v1/admin/site-design",
          "GET /api/v1/admin/site-design/scripts",
          "GET /api/v1/automatic-discounts",
          "POST /api/v1/automatic-discounts",
          "GET /api/v1/automatic-discounts/{discountId}",
          "PUT /api/v1/automatic-discounts/{discountId}",
          "POST /api/v1/automatic-discounts/{discountId}/archive",
          "POST /api/v1/automatic-discounts/{discountId}/restore",
          "GET /api/v1/client-config",
          "GET /api/v1/coupons",
          "POST /api/v1/coupons",
          "GET /api/v1/coupons/{couponId}",
          "PUT /api/v1/coupons/{couponId}",
          "POST /api/v1/coupons/{couponId}/archive",
          "POST /api/v1/coupons/{couponId}/restore",
          "GET /api/v1/coupons/{couponId}/stats",
          "GET /api/v1/location-categories",
          "GET /api/v1/locations",
          "GET /api/v1/locations/{locationId}",
          "GET /api/v1/locations/{locationId}/announcements",
          "GET /api/v1/locations/{locationId}/catering",
          "GET /api/v1/locations/{locationId}/catering-inquiries",
          "GET /api/v1/locations/{locationId}/catering-inquiries/{inquiryId}",
          "PATCH /api/v1/locations/{locationId}/catering-inquiries/{inquiryId}/status",
          "GET /api/v1/locations/{locationId}/catering-menu",
          "GET /api/v1/locations/{locationId}/contact-messages",
          "GET /api/v1/locations/{locationId}/email-settings",
          "PUT /api/v1/locations/{locationId}/email-settings",
          "GET /api/v1/locations/{locationId}/gift-card-offer",
          "GET /api/v1/locations/{locationId}/fees",
          "GET /api/v1/locations/{locationId}/menu",
          "GET /api/v1/locations/{locationId}/menu/items",
          "GET /api/v1/locations/{locationId}/order-times",
          "GET /api/v1/locations/{locationId}/orders/{orderId}/print-jobs",
          "POST /api/v1/locations/{locationId}/orders/{orderId}/print-jobs",
          "POST /api/v1/locations/{locationId}/phone-reservations",
          "GET /api/v1/locations/{locationId}/reservation-options",
          "GET /api/v1/locations/{locationId}/reservation-times",
          "GET /api/v1/locations/{locationId}/reservations",
          "GET /api/v1/locations/{locationId}/reservations/{reservationId}",
          "PUT /api/v1/locations/{locationId}/reservations/{reservationId}",
          "PATCH /api/v1/locations/{locationId}/reservations/{reservationId}/status",
          "GET /api/v1/locations/{locationId}/reviews",
          "DELETE /api/v1/locations/{locationId}/reviews/{reviewId}",
          "GET /api/v1/locations/{locationId}/reviews/{reviewId}",
          "PATCH /api/v1/locations/{locationId}/reviews/{reviewId}",
          "GET /api/v1/loyalty/campaigns",
          "GET /api/v1/loyalty/campaigns/{campaignId}",
          "GET /api/v1/loyalty/program",
          "GET /api/v1/offer-emails/birthday-treat",
          "GET /api/v1/loyalty/rewards",
          "GET /api/v1/loyalty/rewards/{rewardId}",
          "GET /api/v1/loyalty/settings",
          "GET /api/v1/loyalty/stats",
          "GET /api/v1/loyalty/tiers",
          "GET /api/v1/loyalty/tiers/{tierId}",
          "GET /api/v1/orders/analytics",
          "GET /api/v1/orders/analytics/summary",
          "GET /api/v1/site-design",
          "GET /api/v1/site-design/order-scripts",
          "GET /api/v1/site-design/previews/{token}",
          "GET /api/v1/site-design/scripts");

  private static final String PRINTERS = "/api/v1/locations/{locationId}/printers";
  private static final String PRINTER_BROKER =
      "/api/v1/admin/locations/{locationId}/printer-broker";

  /** The files with many guests in them, for administrators only (KAN-409). */
  private static final Set<String> INSIDE_EXPORTS =
      Set.of(
          "GET /api/v1/admin/customers/export",
          "GET /api/v1/coupons/{couponId}/uses/export",
          "GET /api/v1/loyalty/members/export",
          "GET /api/v1/loyalty/redemptions/export",
          "GET /api/v1/loyalty/transactions/export");

  /**
   * The website, loyalty program and a restaurant's own printer broker, which an administrator
   * looks after (KAN-407, KAN-408).
   */
  private static final Set<String> INSIDE_WEBSITE_LOYALTY_PRINTERS =
      Set.of(
          "PUT /api/v1/admin/branding",
          "PUT /api/v1/admin/branding/logo",
          "POST /api/v1/admin/branding/logo-uploads",
          "PUT /api/v1/admin/site-design/draft",
          "POST /api/v1/admin/site-design/image-uploads",
          "POST /api/v1/admin/site-design/images",
          "POST /api/v1/admin/site-design/preview-links",
          "POST /api/v1/admin/site-design/publish",
          "GET /api/v1/coupons/{couponId}/uses",
          "PUT /api/v1/loyalty/settings",
          "POST /api/v1/loyalty/campaigns",
          "PUT /api/v1/loyalty/campaigns/{campaignId}",
          "DELETE /api/v1/loyalty/campaigns/{campaignId}",
          "POST /api/v1/loyalty/campaigns/{campaignId}/restore",
          "POST /api/v1/loyalty/rewards",
          "PUT /api/v1/loyalty/rewards/{rewardId}",
          "DELETE /api/v1/loyalty/rewards/{rewardId}",
          "POST /api/v1/loyalty/rewards/{rewardId}/restore",
          "POST /api/v1/loyalty/tiers",
          "PUT /api/v1/loyalty/tiers/{tierId}",
          "DELETE /api/v1/loyalty/tiers/{tierId}",
          "GET /api/v1/loyalty/members",
          "GET /api/v1/loyalty/members/{userId}",
          "GET /api/v1/loyalty/members/{userId}/transactions",
          "PUT /api/v1/loyalty/members/{userId}/tier-override",
          "DELETE /api/v1/loyalty/members/{userId}/tier-override",
          "GET /api/v1/loyalty/redemptions",
          "GET /api/v1/loyalty/transactions",
          "GET " + PRINTER_BROKER,
          "PUT " + PRINTER_BROKER,
          "DELETE " + PRINTER_BROKER);

  /** What an administrator also reaches. */
  private static final Set<String> INSIDE_AS_ADMIN =
      union(
          union(
              union(INSIDE_AS_BILLING, INSIDE_THE_ADMIN),
              union(INSIDE_EXPORTS, INSIDE_WEBSITE_LOYALTY_PRINTERS)),
          Set.of(
              "PATCH /api/v1/orders/{orderId}/status",
              "PATCH /api/v1/orders/{orderId}/requested-time",
              "POST /api/v1/menu/categories",
              "PATCH /api/v1/menu/categories/{categoryId}",
              "PUT /api/v1/menu/categories/{categoryId}/catering",
              "POST /api/v1/menu/categories/{categoryId}/archive",
              "POST /api/v1/menu/categories/{categoryId}/restore",
              "PUT /api/v1/menu/categories/order",
              "POST /api/v1/menu/items",
              "PATCH /api/v1/menu/items/{itemId}",
              "PUT /api/v1/menu/items/{itemId}/availability",
              "POST /api/v1/menu/items/{itemId}/image-uploads",
              "PUT /api/v1/menu/items/{itemId}/image",
              "PUT /api/v1/menu/items/{itemId}/catering",
              "POST /api/v1/menu/items/{itemId}/archive",
              "POST /api/v1/menu/items/{itemId}/restore",
              "PUT /api/v1/menu/items/order",
              "PUT /api/v1/menu/items/{itemId}/locations/{locationId}",
              "DELETE /api/v1/menu/items/{itemId}/locations/{locationId}",
              "PUT /api/v1/menu/items/{itemId}/modifier-groups",
              "POST /api/v1/menu/modifier-groups",
              "PATCH /api/v1/menu/modifier-groups/{groupId}",
              "POST /api/v1/menu/modifier-groups/{groupId}/archive",
              "POST /api/v1/menu/modifier-groups/{groupId}/restore",
              "POST /api/v1/menu/modifier-groups/{groupId}/choices",
              "PATCH /api/v1/menu/modifier-groups/{groupId}/choices/{choiceId}",
              "POST /api/v1/menu/modifier-groups/{groupId}/choices/{choiceId}/archive",
              "PUT " + CHOICE_AT_LOCATION,
              "DELETE " + CHOICE_AT_LOCATION));

  /** Requests an operator inside a tenant sends only with a code entered just now. */
  private static final Set<String> INSIDE_WITH_FRESH_CODE =
      union(
          INSIDE_EXPORTS,
          Set.of(
              "DELETE /api/v1/loyalty/campaigns/{campaignId}",
              "DELETE /api/v1/loyalty/rewards/{rewardId}",
              "DELETE /api/v1/loyalty/tiers/{tierId}",
              "DELETE " + PRINTERS + "/{printerId}",
              "POST " + PRINTERS + "/{printerId}/broker-login",
              "PUT " + PRINTER_BROKER,
              "DELETE " + PRINTER_BROKER,
              "DELETE " + CUSTOMER_ACCOUNT,
              "DELETE /api/v1/admin/locations/{locationId}/announcements/{announcementId}",
              "DELETE /api/v1/admin/locations/{locationId}/delivery-zones/{zoneId}",
              "DELETE /api/v1/admin/locations/{locationId}/reservation-blocks/{blockId}",
              "DELETE /api/v1/locations/{locationId}/reviews/{reviewId}",
              "POST /api/v1/automatic-discounts/{discountId}/archive",
              "POST /api/v1/coupons/{couponId}/archive",
              "POST /api/v1/orders/{orderId}/refunds",
              "PATCH /api/v1/orders/{orderId}/status",
              "POST /api/v1/menu/categories/{categoryId}/archive",
              "POST /api/v1/menu/items/{itemId}/archive",
              "POST /api/v1/menu/modifier-groups/{groupId}/archive",
              "POST /api/v1/menu/modifier-groups/{groupId}/choices/{choiceId}/archive"));

  /**
   * Operator sign-in: open to no one signed in, and to operators. A tenant token sent there is
   * checked against the operators' keys, fails, and is refused.
   */
  private static final Set<Caller> OPERATOR_SIGN_IN =
      union(EnumSet.of(Caller.ANONYMOUS, Caller.OPERATOR_PASSWORD_STEP), SIGNED_IN_OPERATORS);

  /**
   * The operators' second sign-in step: open only to an operator whose password was right
   * (KAN-245). A fully signed-in operator is refused there, and every other platform route needs
   * both factors.
   */
  private static final Set<Caller> OPERATOR_SECOND_STEP = EnumSet.of(Caller.OPERATOR_PASSWORD_STEP);

  /** A coupon that passes validation. */
  private static final String SAMPLE_COUPON =
      """
      {"code":"SAVE10","type":"PERCENTAGE","percentOff":"10","validFrom":"2027-01-01T00:00:00Z"}\
      """;

  private static final String SAMPLE_DISCOUNT =
      """
      {"name":"Ten off","type":"PERCENT_OFF","percentOff":"10","onWebsite":true,"onTill":true}\
      """;

  /** Owners and managers, who organize the menu. */
  private static final Set<Caller> MENU_EDITORS = EnumSet.of(Caller.MANAGER, Caller.OWNER);

  /** A new item that passes validation, in a category no tenant has. */
  private static final String SAMPLE_ITEM =
      """
      {"categoryId":"%s","name":"Dal","price":"9.50"}\
      """
          .formatted(UUID.randomUUID());

  /** Staff, managers and owners of a location. */
  private static final Set<Caller> STAFF_AND_ABOVE =
      EnumSet.of(Caller.STAFF, Caller.MANAGER, Caller.OWNER);

  /** Owners and managers, who look after a location's reviews. */
  private static final Set<Caller> MANAGERS_AND_OWNERS = EnumSet.of(Caller.MANAGER, Caller.OWNER);

  private static final String REVIEWS = "/api/v1/locations/{locationId}/reviews";

  private static final String PRINT_JOBS =
      "/api/v1/locations/{locationId}/orders/{orderId}/print-jobs";

  private static final String INTEGRATIONS = "/api/v1/admin/locations/{locationId}/integrations";

  private static final String PLATFORM_INTEGRATIONS =
      "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/integrations";

  /** A change to an integration that passes validation. */
  private static final String SAMPLE_INTEGRATION = "{\"enabled\":false}";

  private static final String PRINTER_SETTINGS = "/api/v1/locations/{locationId}/printer-settings";

  private static final String MAIL_ACCOUNT = "/api/v1/admin/mail-account";

  private static final String AUTOMATIC_EMAILS = "/api/v1/admin/automatic-emails";

  /** An automatic email that passes validation. */
  private static final String SAMPLE_AUTOMATIC_EMAIL =
      """
      {"enabled": false, "subject": "We miss you", "message": "Come back soon.",
       "offer": "PERCENT_OFF", "percentOff": "10.00", "validDays": 14, "afterCount": 30}
      """;

  /** A mail account that passes validation. */
  private static final String SAMPLE_MAIL_ACCOUNT =
      """
      {"host": "smtp.example.com", "port": 587, "tlsMode": "STARTTLS",
       "fromAddress": "orders@example.com", "fromName": "Pasta Place"}
      """;

  /** A printer broker that passes validation. */
  private static final String SAMPLE_BROKER =
      "{\"host\": \"mqtt.example.com\", \"username\": \"coneeko\"}";

  private static final String LOYALTY = "/api/v1/loyalty";

  /** Loyalty settings that pass validation. */
  private static final String LOYALTY_SETTINGS =
      """
      {"enabled": true, "pointsPerDollar": "1.00", "pointsDiscountEnabled": true,
       "redeemPoints": 100, "redeemValue": "5.00", "minRedeemPoints": 100,
       "maxRedeemPercent": 50, "signupBonus": 0, "tiersEnabled": false,
       "tierWindowMonths": 12, "expiryEnabled": false, "expiryMonths": 12, "locationIds": []}
      """;

  /** A reward that passes validation, with a minimum tier no tenant has, so nothing is saved. */
  private static final String LOYALTY_REWARD =
      """
      {"name": "Free momo", "type": "AMOUNT_OFF", "pointsCost": 100, "amountOff": "5.00",
       "minTierId": "%s", "locationIds": [], "active": true, "displayOrder": 0}
      """
          .formatted(UUID.randomUUID());

  /** A campaign that passes validation, with a minimum tier no tenant has, so nothing is saved. */
  private static final String LOYALTY_CAMPAIGN =
      """
      {"name": "Double points", "type": "MULTIPLIER", "multiplier": "2.00", "menuItemIds": [],
       "locationIds": [], "daysOfWeek": ["SATURDAY"], "minTierId": "%s", "active": true}
      """
          .formatted(UUID.randomUUID());

  /** A manual points adjustment that passes validation. */
  private static final String LOYALTY_ADJUSTMENT =
      """
      {"points": 10, "reason": "Sorry for the wait", "internalNote": "Complaint by phone"}
      """;

  /** A tier override that passes validation, naming a tier no tenant has. */
  private static final String LOYALTY_TIER_OVERRIDE =
      """
      {"tierId": "%s", "until": null, "note": "VIP guest"}
      """
          .formatted(UUID.randomUUID());

  /** A loyalty member's birthday that passes validation. */
  private static final String LOYALTY_BIRTHDAY =
      """
      {"month": 7, "day": 14}
      """;

  /** A loyalty tier that passes validation. */
  private static final String LOYALTY_TIER =
      """
      {"name": "Gold", "minPoints": 500, "earnMultiplier": "1.50", "active": true}
      """;

  /** Routes that accept operator tokens only, taken from the token filter's own pattern. */
  private static final String PLATFORM_PREFIX =
      AccessTokenConfiguration.PLATFORM_PATHS.replace("**", "");

  /** A path variable such as {@code {id}}, as the handler mapping lists it. */
  private static final Pattern PATH_VARIABLE = Pattern.compile("\\{([^}/]+)}");

  /** A password the policy accepts; the leaked-password check is stubbed below. */
  private static final String PASSWORD = TestData.password();

  /** An announcement that passes validation. */
  private static final String ANNOUNCEMENT =
      json("title", "Closed Monday", "body", "We are closed for the holiday.");

  /** A picture to upload that passes validation. */
  private static final String PICTURE_FILE =
      """
      {"contentType": "image/jpeg", "bytes": 1000}
      """;

  /** An uploaded picture's id that passes validation. */
  private static final String UPLOADED_PICTURE = json("publicId", "dishpatch/matrix/missing.jpg");

  /** A browser's answer to an attempt that does not exist; it passes validation. */
  private static final String PHONE =
      """
      {"app": "CUSTOMER", "pushToken": "ExponentPushToken[authorization-matrix]"}
      """;

  private static final String PASSKEY_ANSWER =
      """
      {"attemptId": "%s", "label": "Phone", "credential": {"type": "public-key"}}
      """
          .formatted(UUID.randomUUID());

  /** Reservation settings that pass validation. */
  private static final String RESERVATION_SETTINGS =
      """
      {"enabled": true, "hours": [{"day": "FRIDAY", "firstSeatingAt": "17:00:00",
       "lastSeatingAt": "21:30:00"}], "slotMinutes": 30, "stayMinutes": 90, "minPartySize": 1,
       "maxPartySize": 8, "guestLimit": 40, "minNoticeMinutes": 60, "maxDaysAhead": 14}
      """;

  /** A guest's booking that passes validation. */
  private static final String RESERVATION =
      """
      {"startsAt": "2099-12-25T18:00:00Z", "partySize": 4, "name": "Ana",
       "email": "%s", "phone": "+12175550123"}
      """
          .formatted(TestData.email());

  /** A message to a location that passes validation. */
  private static final String CONTACT_MESSAGE =
      json(
          "name", "Ana",
          "email", TestData.email(),
          "subject", "QUESTION",
          "message", "Do you have parking?");

  /** A catering inquiry that passes validation. */
  private static final String CATERING_INQUIRY =
      """
      {"name": "Ana", "email": "%s", "phone": "+12175550123", "time": "2099-12-25T18:00:00",
       "guests": 80, "handover": "PICKUP", "message": "Lunch for a team."}
      """
          .formatted(TestData.email());

  /** A phone booking that passes validation. */
  private static final String PHONE_RESERVATION =
      """
      {"time": "2099-12-25T18:00:00", "partySize": 4, "name": "Ana", "phone": "+12175550123"}
      """;

  /** Time to block for reservations that passes validation. */
  private static final String RESERVATION_BLOCK =
      json("from", "2099-01-01T00:00:00", "to", "2099-01-02T00:00:00");

  /** A customer address that passes validation. */
  private static final String ADDRESS =
      """
      {"line1": "1 Main St", "city": "New York", "region": "NY", "postalCode": "10001",
       "countryCode": "US", "isDefault": false}
      """;

  /** A new location that passes validation; the slug is filled in. */
  private static final String NEW_LOCATION =
      """
      {"slug": "%s", "name": "Main Street",
       "address": {"line1": "1 Main St", "city": "New York", "region": "NY",
                   "postalCode": "10001", "countryCode": "US"},
       "phone": "+12125550123", "timeZone": "America/New_York", "currency": "USD",
       "orderPrefix": "MS-"}
      """;

  /** Location details that pass validation. */
  private static final String LOCATION_DETAILS =
      """
      {"name": "Uptown",
       "address": {"line1": "200 W 79th St", "city": "New York", "region": "NY",
                   "postalCode": "10024", "countryCode": "US"},
       "phone": "+12125550199", "timeZone": "America/New_York",
       "taxRate": "0.08875", "restaurantFee": "1.50", "deliveryFee": "4.99",
       "minOrderAmount": "10.00", "preparationMinutes": 25, "lastOrderBufferMinutes": 30,
       "acceptsPickup": true, "acceptsDelivery": true, "acceptingOrders": true,
       "paymentMethods": {"online": true, "cashOnDelivery": false, "cashOnPickup": true},
       "tips": {"enabled": true, "percentages": [12, 18]}, "socialLinks": {},
       "sendOrderEmails": true, "scheduledOrders": {"enabled": true, "daysAhead": 14},
       "autoAcceptOrders": true}
      """;

  /** A radius delivery zone that passes validation. */
  private static final String DELIVERY_ZONE =
      """
      {"name": "Nearby", "kind": "RADIUS", "radiusMeters": 1000, "deliveryFee": "2.50",
       "minOrderAmount": "15.00"}
      """;

  /** A list of category ids that passes validation; an empty list is allowed. */
  private static final String CATEGORY_IDS =
      """
      {"categoryIds": []}
      """;

  /** A plan's terms that pass validation, including the primitive trial days. */
  private static final String PLAN_TERMS =
      """
      {"name": "Starter", "price": "49.00", "currency": "USD", "trialDays": 14}\
      """;

  /** A new plan that passes validation; the code is filled in. */
  private static final String NEW_PLAN =
      """
      {"code": "%s", "terms": %s}
      """;

  /** A plan update that passes validation. */
  private static final String PLAN_UPDATE =
      """
      {"terms": %s, "active": true}
      """
          .formatted(PLAN_TERMS);

  /** A location's billing that passes validation; the plan id is filled in. */
  private static final String LOCATION_BILLING =
      """
      {"planId": "%s", "status": "ACTIVE", "note": "Paid by card"}
      """;

  /** A delivery check for a point, which needs no address lookup. */
  private static final String DELIVERY_CHECK =
      """
      {"point": {"latitude": 40.758, "longitude": -73.9855}}
      """;

  /** A fee tier that passes validation, starting long after any test runs. */
  private static final String FEE_TIER =
      """
      {"currency": "CAD", "foodSubtotalFrom": "25.00", "dishpatchFee": "1.00",
       "effectiveFrom": "2090-01-01T00:00:00Z"}
      """;

  /** A location's fee table that passes validation, starting long after any test runs. */
  private static final String LOCATION_FEE_TIERS =
      """
      {"currency": "CAD", "effectiveFrom": "2090-01-01T00:00:00Z",
       "tiers": [{"foodSubtotalFrom": "0.00", "dishpatchFee": "0.50"}]}
      """;

  /** A processing rate that passes validation, starting long after any test runs. */
  private static final String PROCESSING_RATE =
      """
      {"currency": "CAD", "paymentMethod": "card", "rate": "0.029", "fixedFee": "0.30",
       "effectiveFrom": "2090-01-01T00:00:00Z"}
      """;

  private static final String FEES = "/api/v1/platform/fees";

  private static final String LOCATION_RATES =
      "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/processing-rates";

  private static final String LOCATION_TIERS =
      "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/fee-tiers";

  /**
   * The endpoints, who each one lets through and, for those that take a body, a sample that passes
   * validation. Everyone else gets 401 or 403.
   */
  private static final List<Endpoint> MATRIX =
      List.of(
          new Endpoint(HttpMethod.GET, "/api/v1/auth/csrf", PUBLIC),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/auth/register",
              PUBLIC,
              json("email", TestData.email(), "password", PASSWORD, "name", TestData.fullName())),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/auth/login",
              PUBLIC,
              json("email", TestData.email(), "password", PASSWORD)),
          new Endpoint(HttpMethod.POST, "/api/v1/auth/refresh", PUBLIC),
          new Endpoint(HttpMethod.POST, "/api/v1/auth/logout", PUBLIC),
          new Endpoint(HttpMethod.POST, "/api/v1/auth/logout-all", TENANT_ACCOUNTS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/auth/password/forgot",
              PUBLIC,
              json("email", TestData.email())),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/auth/password/reset",
              PUBLIC,
              json("token", TestData.hex(64), "password", PASSWORD)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/auth/password/change",
              TENANT_ACCOUNTS,
              json("currentPassword", PASSWORD, "newPassword", TestData.password())),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/auth/email/confirm",
              PUBLIC,
              json("token", TestData.hex(64))),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/auth/email/verify",
              PUBLIC,
              json("token", TestData.hex(64))),
          new Endpoint(HttpMethod.POST, "/api/v1/me/email/verification", TENANT_ACCOUNTS),
          new Endpoint(HttpMethod.GET, "/api/v1/me", TENANT_ACCOUNTS),
          new Endpoint(
              HttpMethod.PATCH, "/api/v1/me", TENANT_ACCOUNTS, json("name", TestData.fullName())),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/me/email",
              TENANT_ACCOUNTS,
              json("newEmail", TestData.email(), "currentPassword", PASSWORD)),
          new Endpoint(HttpMethod.GET, "/api/v1/audit-events", EnumSet.of(Caller.OWNER)),
          new Endpoint(HttpMethod.GET, "/api/v1/client-config", PUBLIC),
          new Endpoint(HttpMethod.GET, "/.well-known/jwks/{audience}", PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/branding", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/site-design", PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/site-design/scripts", PUBLIC, "?page=HOME"),
          new Endpoint(HttpMethod.GET, "/api/v1/site-design/order-scripts", PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/site-design/previews/{token}", PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/site-design", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/site-design/scripts", MANAGERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/site-design/draft",
              OWNERS,
              """
              {"top": {"heading": "Fresh momos"},
               "sections": [{"type": "STORY", "enabled": true, "text": "Since 1998"}]}
              """),
          new Endpoint(HttpMethod.POST, "/api/v1/admin/site-design/publish", OWNERS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/admin/site-design/image-uploads", OWNERS, PICTURE_FILE),
          new Endpoint(
              HttpMethod.POST, "/api/v1/admin/site-design/images", OWNERS, UPLOADED_PICTURE),
          new Endpoint(HttpMethod.POST, "/api/v1/admin/site-design/preview-links", MANAGERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/branding",
              OWNERS,
              json("logoUrl", "https://cdn.example.com/logo.png", "brandColor", "#c0392b")),
          new Endpoint(
              HttpMethod.POST, "/api/v1/admin/branding/logo-uploads", OWNERS, PICTURE_FILE),
          new Endpoint(HttpMethod.PUT, "/api/v1/admin/branding/logo", OWNERS, UPLOADED_PICTURE),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/design-requests", OWNERS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/design-requests",
              OWNERS,
              json("note", "A bigger logo, please.")),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/design-requests", OPERATORS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}/design-requests", OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/design-requests/{requestId}/done",
              OPERATORS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}/archived-records", OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/archived-records/{recordId}/restoration",
              ADMIN_OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/billing", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/extras", OWNERS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/auth/csrf", OPERATOR_SIGN_IN),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/auth/login",
              OPERATOR_SIGN_IN,
              json("email", TestData.email(), "password", PASSWORD)),
          new Endpoint(HttpMethod.POST, "/api/v1/platform/auth/refresh", OPERATOR_SIGN_IN),
          new Endpoint(HttpMethod.POST, "/api/v1/platform/auth/logout", OPERATOR_SIGN_IN),
          new Endpoint(
              HttpMethod.POST, "/api/v1/platform/auth/totp/enrolment", OPERATOR_SECOND_STEP),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/auth/totp/enrolment/confirm",
              OPERATOR_SECOND_STEP,
              json("code", TestData.digits(6))),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/auth/totp/verify",
              OPERATOR_SECOND_STEP,
              json("code", TestData.digits(6))),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/auth/totp/step-up",
              OPERATORS,
              json("code", TestData.digits(6))),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/auth/totp/recovery",
              OPERATOR_SECOND_STEP,
              json("code", TestData.hex(10))),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/audit-events", OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/audit-events/export", STEPPED_UP_ADMINS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/reports/order-fees", OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/reports/processing-fees", OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/operators", ADMIN_OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/operators/me", OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/operators/{operatorId}", ADMIN_OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/operators",
              STEPPED_UP_ADMINS,
              json("email", TestData.email(), "name", TestData.fullName(), "role", "SUPPORT")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/operators/{operatorId}/invitation",
              STEPPED_UP_ADMINS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/auth/invitation",
              OPERATOR_SIGN_IN,
              json("token", TestData.hex(43), "password", PASSWORD)),
          new Endpoint(
              HttpMethod.DELETE, "/api/v1/platform/operators/{operatorId}/totp", STEPPED_UP_ADMINS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/operators/me/recovery-codes",
              OPERATORS,
              json("code", TestData.digits(6))),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/operators/me/password",
              OPERATORS,
              json(
                  "currentPassword",
                  PASSWORD,
                  "newPassword",
                  PASSWORD,
                  "code",
                  TestData.digits(6))),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/operators/{operatorId}/password-reset",
              STEPPED_UP_ADMINS,
              json("newPassword", PASSWORD)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/operators/{operatorId}/sign-in-reset",
              STEPPED_UP_ADMINS,
              "{\"authenticatorToo\": false}"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/operators/{operatorId}/disable",
              STEPPED_UP_ADMINS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/platform/operators/{operatorId}/enable", STEPPED_UP_ADMINS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/operators/{operatorId}/revoke-sessions",
              STEPPED_UP_ADMINS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/platform/operators/{operatorId}/unlock", STEPPED_UP_ADMINS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/plans", OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/tenants", OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/tenants/waiting", OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants",
              ADMIN_OPERATORS,
              json("slug", "matrix-%d".formatted(System.nanoTime()), "name", "Matrix Bistro")),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}", OPERATORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}",
              ADMIN_OPERATORS,
              json("name", "Matrix Bistro")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/operator-access",
              STEPPED_UP_OPERATORS,
              json("reason", "Matrix test")),
          // Only for an operator working inside the tenant; see INSIDE_AS_SUPPORT.
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/operator-access/step-up",
              EnumSet.noneOf(Caller.class),
              json("code", TestData.digits(6))),
          new Endpoint(HttpMethod.GET, "/api/v1/operator-access", EnumSet.noneOf(Caller.class)),
          new Endpoint(HttpMethod.DELETE, "/api/v1/operator-access", EnumSet.noneOf(Caller.class)),
          new Endpoint(
              HttpMethod.POST, "/api/v1/operator-access/handover", EnumSet.noneOf(Caller.class)),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/locations/{locationId}/devices", MANAGERS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/admin/locations/{locationId}/device-limit", MANAGERS),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/device-limit",
              OPERATORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/device-limit",
              ADMIN_OPERATORS,
              "{\"limit\":3}"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/locations/{locationId}/devices",
              MANAGERS,
              json("name", "Front counter", "kind", "TILL")),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/admin/locations/{locationId}/devices/{deviceId}",
              MANAGERS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/locations/{locationId}/device-pairing-codes",
              MANAGERS,
              json("name", "Front counter", "kind", "TILL")),
          new Endpoint(
              HttpMethod.POST, "/api/v1/auth/device/pairing", PUBLIC, json("code", "2222-2222")),
          new Endpoint(
              HttpMethod.POST, "/api/v1/auth/device", PUBLIC, json("credential", TestData.hex(43))),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/auth/app/login",
              PUBLIC,
              json("email", "nobody@example.com", "password", "wrong")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/auth/app/passkey/options",
              PUBLIC,
              json("website", "https://shop.example.com")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/auth/app/passkey",
              PUBLIC,
              """
              {"attemptId": "%s", "credential": {"id": "x"}}
              """
                  .formatted(UUID.randomUUID())),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/auth/app/refresh",
              PUBLIC,
              json("refreshToken", TestData.hex(43))),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/auth/app/logout",
              PUBLIC,
              json("refreshToken", TestData.hex(43))),
          new Endpoint(
              HttpMethod.GET, "/api/v1/restaurant-lookup", PUBLIC, "?address=no-such-place"),
          new Endpoint(
              HttpMethod.POST, "/api/v1/restaurant-lookup", PUBLIC, json("code", "2222-2222")),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/admin/locations/{locationId}/devices/{deviceId}/pin-lock",
              MANAGERS),
          new Endpoint(HttpMethod.PUT, "/api/v1/me/pin", STAFF_AND_ABOVE, json("pin", "2580")),
          // Only a paired device calls these; pairedDevice_reachesOnlyWhatItsKindLists proves that.
          new Endpoint(HttpMethod.GET, "/api/v1/device", EnumSet.noneOf(Caller.class)),
          new Endpoint(HttpMethod.DELETE, "/api/v1/device", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/device/staff", EnumSet.noneOf(Caller.class)),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/external-orders/{channel}/{externalId}",
              EnumSet.noneOf(Caller.class),
              SAMPLE_EXTERNAL_ORDER),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/kitchen-receipts",
              EnumSet.noneOf(Caller.class),
              "{\"orders\":[]}"),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/locations/{locationId}/kitchen-receipts",
              EnumSet.noneOf(Caller.class)),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/kitchen-receipts/missing",
              EnumSet.noneOf(Caller.class)),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/email-order-sources", MANAGERS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/email-order-comparisons",
              EnumSet.noneOf(Caller.class),
              "{\"from\":\"2027-01-01T00:00:00Z\",\"to\":\"2027-01-02T00:00:00Z\","
                  + "\"channels\":[\"DOORDASH\"],\"orders\":[]}"),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/email-order-sources",
              MANAGERS,
              "{\"website\":\"OFF\",\"grubhub\":\"OFF\",\"doordash\":\"OFF\"}"),
          new Endpoint(
              HttpMethod.POST, "/api/v1/device/check-ins", EnumSet.noneOf(Caller.class), "{}"),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/other-till-orders",
              EnumSet.noneOf(Caller.class)),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/other-till-orders/{orderId}",
              EnumSet.noneOf(Caller.class),
              "{\"state\":\"IN\",\"otherNumber\":\"7\",\"orderVersion\":1}"),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/other-till-orders/needing-person",
              STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/other-till-orders/{orderId}/answer",
              STAFF_AND_ABOVE,
              json("answer", "RANG_IN")),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/program-warnings", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/device/pin-sign-in",
              EnumSet.noneOf(Caller.class),
              json("pin", "2580")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/device/time-punches",
              EnumSet.noneOf(Caller.class),
              json(
                  "id",
                  UUID.randomUUID().toString(),
                  "userId",
                  UUID.randomUUID().toString(),
                  "kind",
                  "CLOCK_IN",
                  "at",
                  "2026-12-31T14:00:00Z")),
          // Only someone who entered their PIN on one; personOnTill_reachesOnlyTheTillsList.
          new Endpoint(HttpMethod.GET, "/api/v1/me/time-clock", EnumSet.noneOf(Caller.class)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/me/time-clock/punches",
              EnumSet.noneOf(Caller.class),
              json("id", UUID.randomUUID().toString(), "kind", "CLOCK_IN")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/device/approvals",
              EnumSet.noneOf(Caller.class),
              json("action", "CASH_DRAWER", "pin", "2580")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/drawer-sessions",
              EnumSet.noneOf(Caller.class),
              json("openingFloat", "100.00")),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/drawer-sessions/current",
              EnumSet.noneOf(Caller.class)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/drawer-sessions/current/movements",
              EnumSet.noneOf(Caller.class),
              json("kind", "PAY_IN", "amount", "20.00", "reason", "More change")),
          new Endpoint(HttpMethod.GET, "/api/v1/locations/{locationId}/drawer-sessions", MANAGERS),
          // People's hours: for the managers of their location and the owners, and for no operator.
          new Endpoint(HttpMethod.GET, "/api/v1/admin/locations/{locationId}/time-clock", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/locations/{locationId}/time-sheet", MANAGERS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/admin/locations/{locationId}/time-sheet/export", MANAGERS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/locations/{locationId}/time-entries",
              MANAGERS,
              """
              {"userId":"00000000-0000-7000-8000-000000000001","times":%s,"reason":"Forgot"}
              """
                  .formatted(SAMPLE_SHIFT)),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/time-entries/{timeEntryId}", MANAGERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/time-entries/{timeEntryId}",
              MANAGERS,
              "{\"times\":%s,\"reason\":\"Forgot\"}".formatted(SAMPLE_SHIFT)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/time-entries/{timeEntryId}/removal",
              MANAGERS,
              json("reason", "Clocked in by mistake")),
          new Endpoint(
              HttpMethod.GET, "/api/v1/admin/locations/{locationId}/time-clock-settings", MANAGERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/locations/{locationId}/time-clock-settings",
              EnumSet.of(Caller.OWNER),
              "{\"weekStartsOn\":\"MONDAY\",\"paidBreaks\":true,\"unpaidBreaks\":true}"),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/drawer-sessions/{sessionId}",
              STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/drawer-sessions/{sessionId}/close",
              STAFF_AND_ABOVE,
              json("counted", "100.00")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/drawer-sessions/{sessionId}/reopen",
              STAFF_AND_ABOVE,
              json("reason", "Counted wrong")),
          // Only staff at a paired till, which no caller here is.
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/drawer-sessions/last-closed",
              EnumSet.noneOf(Caller.class)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/drawer-sessions/{sessionId}/print-jobs",
              STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/printers/{printerId}/drawer",
              MANAGERS,
              "{}"),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/orders/{orderId}/staff-discount",
              STAFF_AND_ABOVE,
              json("percent", "10", "reason", "COMPLAINT")),
          new Endpoint(
              HttpMethod.DELETE, "/api/v1/orders/{orderId}/staff-discount", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/orders/{orderId}/lines/{lineId}/staff-discount",
              STAFF_AND_ABOVE,
              json("kind", "FREE", "reason", "COMPLAINT")),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/orders/{orderId}/lines/{lineId}/staff-discount",
              STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/orders/{orderId}/tax-exemption",
              STAFF_AND_ABOVE,
              json("name", "Lincoln School", "number", "E-1")),
          new Endpoint(
              HttpMethod.DELETE, "/api/v1/orders/{orderId}/tax-exemption", STAFF_AND_ABOVE),
          new Endpoint(HttpMethod.GET, "/api/v1/orders/{orderId}/rewards", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/orders/{orderId}/rewards",
              STAFF_AND_ABOVE,
              json("points", "100")),
          new Endpoint(HttpMethod.DELETE, "/api/v1/orders/{orderId}/rewards", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/orders/{orderId}/coupon",
              STAFF_AND_ABOVE,
              json("code", "SAVE10")),
          new Endpoint(HttpMethod.DELETE, "/api/v1/orders/{orderId}/coupon", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/locations/{locationId}/staff-discount-limit",
              OWNERS,
              json("percent", "10")),
          new Endpoint(
              HttpMethod.GET, "/api/v1/admin/locations/{locationId}/take-off-approval", OWNERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/locations/{locationId}/take-off-approval",
              OWNERS,
              "{\"needed\":false}"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/till-payments",
              EnumSet.noneOf(Caller.class),
              json("way", "CASH", "due", "20.00")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/till-payments/quote",
              EnumSet.noneOf(Caller.class),
              "{\"items\":[{\"lineId\":\"01a2cefe-6a01-74e2-bfe6-b71e465fbbee\",\"units\":1}]}"),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/orders/{orderId}/till-payments/{paymentId}/tip",
              EnumSet.noneOf(Caller.class),
              json("tip", "3.00")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/till-payments/{paymentId}/returns",
              EnumSet.noneOf(Caller.class),
              json("reason", "Changed")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/till-payments/{paymentId}/correction",
              EnumSet.noneOf(Caller.class),
              json("way", "CASH")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/cash-payments",
              EnumSet.noneOf(Caller.class),
              json("given", "20.00")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/cash-refunds",
              EnumSet.noneOf(Caller.class),
              "{\"kind\":\"FULL\",\"reason\":\"Cold food\"}"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/card-machine-payments",
              EnumSet.noneOf(Caller.class),
              json("reference", "4242")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/card-machine-refunds",
              EnumSet.noneOf(Caller.class),
              "{\"kind\":\"FULL\",\"reason\":\"Cold food\"}"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/delivery-service-payments",
              EnumSet.noneOf(Caller.class),
              json("service", "DOORDASH")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/delivery-service-refunds",
              EnumSet.noneOf(Caller.class),
              "{\"kind\":\"FULL\",\"reason\":\"Cold food\"}"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/custom-tender-payments",
              EnumSet.noneOf(Caller.class),
              json("tenderId", "0199d8a4-0000-7000-8000-000000000001")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/custom-tender-refunds",
              EnumSet.noneOf(Caller.class),
              "{\"kind\":\"FULL\",\"reason\":\"Cold food\"}"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/gift-card-refunds",
              EnumSet.noneOf(Caller.class),
              "{\"kind\":\"FULL\",\"reason\":\"Cold food\"}"),
          new Endpoint(HttpMethod.GET, "/api/v1/locations/{locationId}/gift-card-offer", PUBLIC),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/gift-card-purchases",
              PUBLIC,
              json("amount", "25.00", "name", "Sam", "email", TestData.email())),
          new Endpoint(HttpMethod.GET, "/api/v1/gift-card-purchases/{purchaseId}", PUBLIC),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/gift-cards/balance",
              PUBLIC,
              json("code", "ABCD-EFGH-JKMN-PQRS")),
          new Endpoint(HttpMethod.POST, "/api/v1/gift-cards/{cardId}/online-refund", MANAGERS),
          new Endpoint(HttpMethod.POST, "/api/v1/gift-cards/{cardId}/emails", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/gift-cards/settings", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PUT, "/api/v1/gift-cards/settings", OWNERS, "{\"soldAtTills\":true}"),
          new Endpoint(HttpMethod.GET, "/api/v1/gift-cards", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/gift-cards/{cardId}", MANAGERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/gift-cards/{cardId}/blocked",
              MANAGERS,
              "{\"blocked\":true}"),
          new Endpoint(HttpMethod.POST, "/api/v1/gift-cards/{cardId}/replacement", MANAGERS),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/gift-cards/report",
              MANAGERS,
              "?from=2026-12-01&to=2026-12-02"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/gift-cards",
              EnumSet.noneOf(Caller.class),
              json("amount", "20.00", "way", "CASH")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/gift-cards/lookup",
              EnumSet.noneOf(Caller.class),
              json("code", "2222-2222-2222-2222")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/gift-cards/{cardId}/additions",
              EnumSet.noneOf(Caller.class),
              json("amount", "20.00", "way", "CASH")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/gift-cards/{cardId}/payouts",
              EnumSet.noneOf(Caller.class),
              json("way", "CASH")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/gift-cards/{cardId}/print-jobs",
              EnumSet.noneOf(Caller.class)),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/orders/{orderId}/reader-payments",
              EnumSet.noneOf(Caller.class)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/reader-payments",
              EnumSet.noneOf(Caller.class),
              "{\"readerId\":\"tmr_1\",\"due\":\"20.00\",\"askTip\":false}"),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/orders/{orderId}/reader-payments/{paymentId}",
              EnumSet.noneOf(Caller.class)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/reader-payments/{paymentId}/again",
              EnumSet.noneOf(Caller.class),
              "{\"askTip\":false}"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/reader-payments/{paymentId}/cancel",
              EnumSet.noneOf(Caller.class)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/card-reader-refunds",
              EnumSet.noneOf(Caller.class),
              "{\"kind\":\"FULL\",\"reason\":\"Cold food\"}"),
          new Endpoint(
              HttpMethod.PUT, "/api/v1/orders/{orderId}/staff-order", STAFF_AND_ABOVE, SAMPLE_CART),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/customer-searches",
              EnumSet.noneOf(Caller.class),
              json("search", "sara")),
          new Endpoint(HttpMethod.GET, "/api/v1/locations/{locationId}/caller-id", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/caller-id",
              MANAGERS,
              "{\"on\":true}"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/calls",
              EnumSet.noneOf(Caller.class),
              json("type", "RINGING")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/call-searches",
              EnumSet.noneOf(Caller.class),
              json("view", "TODAY")),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/calls/{callId}",
              EnumSet.noneOf(Caller.class)),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/calls/{callId}/customer",
              EnumSet.noneOf(Caller.class),
              json("name", "Sara")),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/calls/{callId}/order",
              EnumSet.noneOf(Caller.class),
              json("orderId", "0199d8a4-0000-7000-8000-000000000001")),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/calls/{callId}/settled",
              EnumSet.noneOf(Caller.class)),
          new Endpoint(HttpMethod.GET, "/api/v1/locations/{locationId}/day-sales", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/day-sales/print-jobs",
              STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/online-orders", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/online-orders",
              MANAGERS,
              "{\"paused\": false}"),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/customers/{customerId}/orders",
              EnumSet.noneOf(Caller.class)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/auth/operator-access",
              PUBLIC,
              json("code", TestData.hex(43))),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/suspend",
              STEPPED_UP_ADMINS,
              json("reason", "Matrix test")),
          new Endpoint(
              HttpMethod.POST, "/api/v1/platform/tenants/{tenantId}/reactivate", ADMIN_OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/archive",
              STEPPED_UP_ADMINS,
              json("reason", "Matrix test")),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}/branding", OPERATORS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}/customer-app", OPERATORS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}/site-design", OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/site-design/preview-links",
              OPERATORS,
              SAMPLE_LOOK),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/site-design/look",
              ADMIN_OPERATORS,
              SAMPLE_LOOK),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/site-design/sections",
              ADMIN_OPERATORS,
              SAMPLE_SECTION_ORDER),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/site-design/html-blocks",
              STEPPED_UP_ADMINS,
              SAMPLE_HTML_BLOCK),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/site-design/html-blocks/{blockId}",
              STEPPED_UP_ADMINS,
              SAMPLE_HTML_BLOCK),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/platform/tenants/{tenantId}/site-design/html-blocks/{blockId}",
              ADMIN_OPERATORS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}/site-design/scripts", OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/site-design/scripts",
              STEPPED_UP_ADMINS,
              SAMPLE_SCRIPT),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/site-design/scripts/{scriptId}",
              STEPPED_UP_ADMINS,
              SAMPLE_SCRIPT),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/site-design/scripts/{scriptId}/disable",
              ADMIN_OPERATORS),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/platform/tenants/{tenantId}/site-design/scripts/{scriptId}",
              ADMIN_OPERATORS),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/platform/tenants/{tenantId}/site-design/script-revisions/{revisionId}",
              OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}/members", OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/members/invitations",
              STEPPED_UP_ADMINS,
              json("email", TestData.email(), "name", TestData.fullName(), "role", "OWNER")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/members/{userId}/invitation",
              STEPPED_UP_ADMINS),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/platform/tenants/{tenantId}/members/{userId}/invitation",
              ADMIN_OPERATORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/members/{userId}/role",
              STEPPED_UP_ADMINS,
              json("role", "STAFF")),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/branding",
              ADMIN_OPERATORS,
              json("logoUrl", "https://cdn.example.com/logo.png", "brandColor", "#c0392b")),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/customer-app",
              ADMIN_OPERATORS,
              json("storeId", "com.momohouse.app")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/branding/logo-uploads",
              ADMIN_OPERATORS,
              PICTURE_FILE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/branding/logo",
              ADMIN_OPERATORS,
              UPLOADED_PICTURE),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}/locations", OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/locations",
              ADMIN_OPERATORS,
              NEW_LOCATION.formatted("matrix-%d".formatted(System.nanoTime()))),
          new Endpoint(
              HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}/locations/archived", OPERATORS),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}",
              OPERATORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}",
              ADMIN_OPERATORS,
              LOCATION_DETAILS),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}",
              STEPPED_UP_ADMINS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/restore",
              ADMIN_OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/location-categories", OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/printers/{cpuId}/broker-login",
              STEPPED_UP_OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/location-categories",
              ADMIN_OPERATORS,
              json("name", "Matrix %d".formatted(System.nanoTime()))),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/location-categories/{categoryId}",
              ADMIN_OPERATORS,
              json("name", "Matrix %d".formatted(System.nanoTime()))),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/location-categories/order",
              ADMIN_OPERATORS,
              CATEGORY_IDS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/location-categories/{categoryId}/archive",
              ADMIN_OPERATORS),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/categories",
              OPERATORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/categories",
              ADMIN_OPERATORS,
              CATEGORY_IDS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}/domains", OPERATORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/domains",
              STEPPED_UP_ADMINS,
              json("domain", "matrix-%d.example.com".formatted(System.nanoTime()))),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/tenants/{tenantId}/domains/{domainId}/verification",
              OPERATORS),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/platform/tenants/{tenantId}/domains/{domainId}",
              STEPPED_UP_ADMINS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/platform/plans",
              BILLING_OPERATORS,
              NEW_PLAN.formatted("matrix-%d".formatted(System.nanoTime()), PLAN_TERMS)),
          new Endpoint(
              HttpMethod.PUT, "/api/v1/platform/plans/{planId}", BILLING_OPERATORS, PLAN_UPDATE),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/billing",
              OPERATORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/billing",
              BILLING_OPERATORS,
              LOCATION_BILLING.formatted(UUID.randomUUID())),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/extras", OPERATORS),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/extras/{extra}", OPERATORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/extras/{extra}",
              BILLING_OPERATORS,
              """
              {"monthlyPrice": "149.00", "setupFee": "199.00", "currency": "USD", "trialDays": 0}
              """),
          new Endpoint(HttpMethod.GET, "/api/v1/platform/tenants/{tenantId}/extras", OPERATORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/extras/{extra}",
              BILLING_OPERATORS,
              json("status", "ACTIVE")),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/extras",
              OPERATORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/extras/{extra}",
              BILLING_OPERATORS,
              json("status", "ACTIVE")),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/users", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/users/{userId}", MANAGERS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/users/invitations",
              MANAGERS,
              json("email", TestData.email(), "name", TestData.fullName(), "role", "STAFF")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/users",
              MANAGERS,
              """
              {"name":"Ana","pin":"2580","locationId":"%s"}
              """
                  .formatted(UUID.randomUUID())),
          new Endpoint(
              HttpMethod.PUT, "/api/v1/admin/users/{userId}/pin", MANAGERS, json("pin", "2580")),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/users/{userId}/employee-number",
              MANAGERS,
              json("employeeNumber", "1042")),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/users/{userId}/pay-access",
              OWNERS,
              """
              {"allowed":true}
              """),
          // A manager gets as far as their own account, which says whether they see pay.
          new Endpoint(HttpMethod.GET, "/api/v1/admin/users/{userId}/pay-rates", MANAGERS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/users/{userId}/pay-rates",
              MANAGERS,
              """
              {"startsOn":"2026-01-01","hourlyRate":"16.50"}
              """),
          new Endpoint(
              HttpMethod.DELETE, "/api/v1/admin/users/{userId}/pay-rates/{rateId}", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/locations/{locationId}/labor-cost", MANAGERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/users/{userId}/email",
              MANAGERS,
              json("email", TestData.email())),
          new Endpoint(
              HttpMethod.PUT, "/api/v1/admin/users/{userId}/role", MANAGERS, json("role", "STAFF")),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/users/{userId}/status",
              MANAGERS,
              json("status", "ACTIVE")),
          new Endpoint(HttpMethod.GET, "/api/v1/me/passkeys", TENANT_ACCOUNTS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/me/passkeys/options",
              TENANT_ACCOUNTS,
              json("currentPassword", PASSWORD)),
          new Endpoint(HttpMethod.POST, "/api/v1/me/passkeys", TENANT_ACCOUNTS, PASSKEY_ANSWER),
          new Endpoint(HttpMethod.DELETE, "/api/v1/me/passkeys/{passkeyId}", TENANT_ACCOUNTS),
          new Endpoint(HttpMethod.POST, "/api/v1/auth/passkey/options", PUBLIC),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/auth/passkey",
              PUBLIC,
              PASSKEY_ANSWER.replace("\"label\": \"Phone\", ", "")),
          new Endpoint(HttpMethod.GET, "/api/v1/me/authenticator", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/me/authenticator",
              STAFF_AND_ABOVE,
              json("currentPassword", PASSWORD)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/me/authenticator/confirmation",
              STAFF_AND_ABOVE,
              json("code", TestData.digits(6))),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/me/authenticator/recovery-codes",
              STAFF_AND_ABOVE,
              json("code", TestData.digits(6))),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/me/authenticator/removal",
              STAFF_AND_ABOVE,
              json("code", TestData.digits(6))),
          new Endpoint(HttpMethod.DELETE, "/api/v1/admin/users/{userId}/authenticator", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/sign-in-settings", OWNERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/sign-in-settings",
              OWNERS,
              "{\"secondFactorRequired\": false}"),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/program-access-settings", MANAGERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/program-access-settings",
              OWNERS,
              "{\"allowed\": false}"),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/program-connections", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/program-calls", MANAGERS),
          new Endpoint(
              HttpMethod.DELETE, "/api/v1/admin/program-connections/{connectionId}", MANAGERS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/program-requests/review",
              MANAGERS,
              json("query", "client_id=unknown")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/program-requests/approval",
              MANAGERS,
              json("query", "client_id=unknown")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/program-requests/refusal",
              MANAGERS,
              json("query", "client_id=unknown")),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/platform/tenants/{tenantId}/members/{userId}/authenticator",
              STEPPED_UP_ADMINS),
          new Endpoint(HttpMethod.GET, "/api/v1/me/export", CUSTOMERS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/me/deletion", CUSTOMERS, json("currentPassword", PASSWORD)),
          new Endpoint(HttpMethod.GET, "/api/v1/me/addresses", CUSTOMERS),
          new Endpoint(HttpMethod.POST, "/api/v1/me/addresses", CUSTOMERS, ADDRESS),
          new Endpoint(HttpMethod.GET, "/api/v1/me/addresses/{addressId}", CUSTOMERS),
          new Endpoint(HttpMethod.PUT, "/api/v1/me/addresses/{addressId}", CUSTOMERS, ADDRESS),
          new Endpoint(HttpMethod.DELETE, "/api/v1/me/addresses/{addressId}", CUSTOMERS),
          new Endpoint(HttpMethod.GET, "/api/v1/locations", PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/location-categories", PUBLIC),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/delivery-check",
              PUBLIC,
              DELIVERY_CHECK),
          new Endpoint(HttpMethod.GET, "/api/v1/locations/{locationId}/announcements", PUBLIC),
          new Endpoint(
              HttpMethod.GET, "/api/v1/admin/locations/{locationId}/announcements", MANAGERS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/locations/{locationId}/announcements",
              MANAGERS,
              ANNOUNCEMENT),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/locations/{locationId}/announcements/{announcementId}",
              MANAGERS,
              ANNOUNCEMENT),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/admin/locations/{locationId}/announcements/{announcementId}",
              MANAGERS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/locations/{locationId}/announcements/{announcementId}/image-uploads",
              MANAGERS,
              PICTURE_FILE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/locations/{locationId}/announcements/{announcementId}/image",
              MANAGERS,
              UPLOADED_PICTURE),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/admin/locations/{locationId}/reservation-settings",
              MANAGERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/locations/{locationId}/reservation-settings",
              MANAGERS,
              RESERVATION_SETTINGS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/admin/locations/{locationId}/reservation-blocks", MANAGERS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/reservation-options", PUBLIC),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/reservation-times",
              PUBLIC,
              "?date=2099-12-25&partySize=4"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/reservations",
              EnumSet.of(Caller.ANONYMOUS, Caller.CUSTOMER),
              RESERVATION),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/reservations",
              STAFF_AND_ABOVE,
              "?date=2099-12-25"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/phone-reservations",
              STAFF_AND_ABOVE,
              PHONE_RESERVATION),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/reservations/{reservationId}",
              STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/reservations/{reservationId}",
              STAFF_AND_ABOVE,
              "{\"time\":\"2099-12-25T18:00:00\",\"partySize\":4}"),
          new Endpoint(
              HttpMethod.PATCH,
              "/api/v1/locations/{locationId}/reservations/{reservationId}/status",
              STAFF_AND_ABOVE,
              json("status", "SEATED")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/contact-messages",
              PUBLIC,
              CONTACT_MESSAGE),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/contact-messages", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/catering-inquiries",
              PUBLIC,
              CATERING_INQUIRY),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/catering-inquiries",
              STAFF_AND_ABOVE,
              "?status=NEW"),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/catering-inquiries/{inquiryId}",
              STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PATCH,
              "/api/v1/locations/{locationId}/catering-inquiries/{inquiryId}/status",
              STAFF_AND_ABOVE,
              json("status", "CONTACTED")),
          new Endpoint(HttpMethod.GET, "/api/v1/reservations/links/{token}", PUBLIC),
          new Endpoint(HttpMethod.POST, "/api/v1/reservations/links/{token}/cancellation", PUBLIC),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/locations/{locationId}/reservation-blocks",
              MANAGERS,
              RESERVATION_BLOCK),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/admin/locations/{locationId}/reservation-blocks/{blockId}",
              MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/locations/{locationId}", PUBLIC),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/order-times",
              PUBLIC,
              "?fulfillment=PICKUP"),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/email-settings",
              EnumSet.of(Caller.MANAGER, Caller.OWNER)),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/email-settings",
              EnumSet.of(Caller.MANAGER, Caller.OWNER),
              """
              {"orderConfirmed": true, "orderReady": true, "orderOutForDelivery": true}
              """),
          new Endpoint(HttpMethod.POST, "/api/v1/me/phones", TENANT_ACCOUNTS, PHONE),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/lookup/{token}/phones",
              PUBLIC,
              json("pushToken", "ExponentPushToken[authorization-matrix]")),
          new Endpoint(HttpMethod.DELETE, "/api/v1/phones/{phoneId}", PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/me/push-preferences", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/me/push-preferences",
              STAFF_AND_ABOVE,
              """
              {"locations": []}
              """),
          // Turning order emails off works before the address is confirmed.
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/me/email-preferences",
              EnumSet.of(Caller.CUSTOMER, Caller.UNVERIFIED_CUSTOMER)),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/me/email-preferences",
              EnumSet.of(Caller.CUSTOMER, Caller.UNVERIFIED_CUSTOMER),
              """
              {"orderUpdates": false}
              """),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/staff", EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/staff/{userId}",
              EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/locations/{locationId}/staff/{userId}",
              EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.GET, "/api/v1/users/{userId}/locations", EnumSet.of(Caller.OWNER)),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/locations", MANAGERS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/locations",
              OWNERS,
              NEW_LOCATION.formatted("matrix-%d".formatted(System.nanoTime()))),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/locations/{locationId}", MANAGERS),
          new Endpoint(
              HttpMethod.PUT, "/api/v1/admin/locations/{locationId}", MANAGERS, LOCATION_DETAILS),
          new Endpoint(HttpMethod.DELETE, "/api/v1/admin/locations/{locationId}", OWNERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/locations/{locationId}/hours",
              MANAGERS,
              """
              {"windows": [{"day": "MONDAY", "opensAt": "11:00:00", "closesAt": "22:00:00"}]}
              """),
          new Endpoint(
              HttpMethod.POST, "/api/v1/admin/locations/{locationId}/closure", MANAGERS, "{}"),
          new Endpoint(HttpMethod.DELETE, "/api/v1/admin/locations/{locationId}/closure", MANAGERS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/admin/locations/{locationId}/maps-config", MANAGERS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/locations/{locationId}/image-uploads",
              MANAGERS,
              PICTURE_FILE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/locations/{locationId}/image",
              MANAGERS,
              UPLOADED_PICTURE),
          new Endpoint(HttpMethod.DELETE, "/api/v1/admin/locations/{locationId}/image", MANAGERS),
          new Endpoint(HttpMethod.POST, "/api/v1/admin/locations/{locationId}/geocode", MANAGERS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/admin/locations/{locationId}/delivery-zones", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/orders", TENANT_ACCOUNTS),
          new Endpoint(HttpMethod.GET, "/api/v1/orders/{orderId}", TENANT_ACCOUNTS),
          new Endpoint(HttpMethod.GET, "/api/v1/orders/{orderId}/events", TENANT_ACCOUNTS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/order-events", STAFF_AND_ABOVE),
          new Endpoint(HttpMethod.GET, "/api/v1/orders/upcoming", STAFF_AND_ABOVE),
          new Endpoint(HttpMethod.GET, "/api/v1/orders/status-counts", STAFF_AND_ABOVE),
          new Endpoint(HttpMethod.GET, "/api/v1/orders/{orderId}/fee-split", MANAGERS_AND_OWNERS),
          new Endpoint(
              HttpMethod.PATCH,
              "/api/v1/orders/{orderId}/requested-time",
              STAFF_AND_ABOVE,
              "{\"requestedTime\":\"2027-01-01T18:00:00Z\"}"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/receipt-emails",
              STAFF_AND_ABOVE,
              json("email", "guest@example.com")),
          new Endpoint(
              HttpMethod.PATCH,
              "/api/v1/orders/{orderId}/status",
              STAFF_AND_ABOVE,
              "{\"status\":\"CONFIRMED\"}"),
          new Endpoint(HttpMethod.POST, "/api/v1/orders/{orderId}/status/undo", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/locations/{locationId}/delivery-zones",
              MANAGERS,
              DELIVERY_ZONE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/locations/{locationId}/delivery-zones/{zoneId}",
              MANAGERS,
              DELIVERY_ZONE),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/admin/locations/{locationId}/delivery-zones/{zoneId}",
              MANAGERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/locations/{locationId}/special-hours/{date}",
              MANAGERS,
              json("opensAt", "11:00:00", "closesAt", "15:00:00")),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/admin/locations/{locationId}/special-hours/{date}",
              MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/menu/categories", MENU_EDITORS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/menu/categories", MENU_EDITORS, json("name", "Drinks")),
          new Endpoint(
              HttpMethod.PATCH,
              "/api/v1/menu/categories/{categoryId}",
              MENU_EDITORS,
              json("name", "Drinks")),
          new Endpoint(
              HttpMethod.POST, "/api/v1/menu/categories/{categoryId}/archive", MENU_EDITORS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/menu/categories/{categoryId}/restore", MENU_EDITORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/menu/categories/order",
              MENU_EDITORS,
              "{\"categoryIds\":[]}"),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/menu/items",
              MENU_EDITORS,
              "?categoryId=%s".formatted(UUID.randomUUID())),
          new Endpoint(HttpMethod.POST, "/api/v1/menu/items", MENU_EDITORS, SAMPLE_ITEM),
          new Endpoint(
              HttpMethod.PATCH, "/api/v1/menu/items/{itemId}", MENU_EDITORS, json("name", "Dal")),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/menu/items/{itemId}/availability",
              MENU_EDITORS,
              json("availability", "AVAILABLE")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/menu/items/{itemId}/image-uploads",
              MENU_EDITORS,
              PICTURE_FILE),
          new Endpoint(
              HttpMethod.PUT, "/api/v1/menu/items/{itemId}/image", MENU_EDITORS, UPLOADED_PICTURE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/menu/items/{itemId}/catering",
              MENU_EDITORS,
              json("offeredFor", "BOTH")),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/menu/categories/{categoryId}/catering",
              MENU_EDITORS,
              json("offeredFor", "BOTH")),
          new Endpoint(HttpMethod.POST, "/api/v1/menu/items/{itemId}/archive", MENU_EDITORS),
          new Endpoint(HttpMethod.POST, "/api/v1/menu/items/{itemId}/restore", MENU_EDITORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/menu/items/order",
              MENU_EDITORS,
              """
              {"categoryId":"%s","itemIds":[]}\
              """
                  .formatted(UUID.randomUUID())),
          new Endpoint(HttpMethod.GET, "/api/v1/menu/items/{itemId}/locations", MENU_EDITORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/menu/items/{itemId}/locations/{locationId}",
              MENU_EDITORS,
              json("availability", "AVAILABLE")),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/menu/items/{itemId}/locations/{locationId}",
              MENU_EDITORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/menu/items/{itemId}/modifier-groups",
              MENU_EDITORS,
              "{\"groupIds\":[]}"),
          new Endpoint(HttpMethod.GET, "/api/v1/menu/modifier-groups", MENU_EDITORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/menu/modifier-groups",
              MENU_EDITORS,
              "{\"name\":\"Spice\",\"minChoices\":0,\"choices\":[]}"),
          new Endpoint(
              HttpMethod.PATCH,
              "/api/v1/menu/modifier-groups/{groupId}",
              MENU_EDITORS,
              json("name", "Spice")),
          new Endpoint(
              HttpMethod.POST, "/api/v1/menu/modifier-groups/{groupId}/archive", MENU_EDITORS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/menu/modifier-groups/{groupId}/restore", MENU_EDITORS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/menu/modifier-groups/{groupId}/choices",
              MENU_EDITORS,
              "{\"name\":\"Hot\"}"),
          new Endpoint(
              HttpMethod.PATCH,
              "/api/v1/menu/modifier-groups/{groupId}/choices/{choiceId}",
              MENU_EDITORS,
              json("name", "Hot")),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/menu/modifier-groups/{groupId}/choices/{choiceId}/archive",
              MENU_EDITORS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/menu/modifier-groups/{groupId}/locations", MENU_EDITORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/menu/modifier-groups/{groupId}/choices/{choiceId}/locations/{locationId}",
              MENU_EDITORS,
              "{\"available\":true}"),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/menu/modifier-groups/{groupId}/choices/{choiceId}/locations/{locationId}",
              MENU_EDITORS),
          new Endpoint(HttpMethod.GET, REVIEWS, PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/locations/{locationId}/menu", PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/locations/{locationId}/catering", PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/locations/{locationId}/catering-menu", PUBLIC),
          new Endpoint(
              HttpMethod.GET, "/api/v1/admin/locations/{locationId}/catering-settings", MANAGERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/admin/locations/{locationId}/catering-settings",
              MANAGERS,
              """
              {"enabled": true,
               "hours": [{"day": "MONDAY", "opensAt": "11:00:00", "closesAt": "22:00:00"}],
               "minNoticeDays": 1, "daysAhead": 14, "preparationMinutes": 120,
               "minOrderAmount": "100.00"}
              """),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/menu/items", PUBLIC, "?q=dal"),
          new Endpoint(
              HttpMethod.POST, "/api/v1/locations/{locationId}/cart-check", PUBLIC, SAMPLE_CART),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/order-quotes",
              EnumSet.of(Caller.ANONYMOUS, Caller.CUSTOMER, Caller.UNVERIFIED_CUSTOMER),
              SAMPLE_ORDER),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/orders",
              EnumSet.of(Caller.ANONYMOUS, Caller.CUSTOMER),
              SAMPLE_ORDER),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/staff-orders",
              STAFF_AND_ABOVE,
              SAMPLE_CART),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/staff-order-quotes",
              STAFF_AND_ABOVE,
              SAMPLE_CART),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/removed-offline-orders/{tillOrderId}",
              STAFF_AND_ABOVE,
              """
              {"number":"FC-1","total":"1.00","cashTaken":"1.00","takenAt":"2027-01-01T12:00:00Z",\
              "refusal":"x","removedBy":"00000000-0000-0000-0000-000000000001",\
              "removedAt":"2027-01-01T12:00:00Z"}\
              """),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/staff-menu", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/kitchen-tickets", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/kitchen-tickets/bumped",
              STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/kitchen-tickets/{orderId}/lines/{lineId}/done",
              STAFF_AND_ABOVE,
              SAMPLE_DONE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/kitchen-tickets/{orderId}/priority",
              STAFF_AND_ABOVE,
              SAMPLE_PRIORITY),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/kitchen-tickets/{orderId}/place",
              STAFF_AND_ABOVE,
              "{}"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/kitchen-tickets/{orderId}/print",
              STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/kitchen-tickets/{orderId}/start",
              STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/kitchen-tickets/{orderId}/bump",
              STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/kitchen-tickets/{orderId}/recall",
              STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/kitchen-setup", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/kitchen-setup",
              MANAGERS,
              SAMPLE_KITCHEN),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/dining-setup", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/dining-setup",
              MANAGERS,
              "{\"tablesOn\":false,\"rooms\":[],\"courses\":[]}"),
          new Endpoint(HttpMethod.PUT, "/api/v1/orders/{orderId}/table", STAFF_AND_ABOVE, "{}"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/course-sends",
              STAFF_AND_ABOVE,
              json("courseId", UUID.randomUUID().toString())),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/moved-lines",
              STAFF_AND_ABOVE,
              json("toOrderId", UUID.randomUUID().toString())),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/orders/{orderId}/service-charge",
              STAFF_AND_ABOVE,
              "{\"charged\":true}"),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/orders/{orderId}/taken-out",
              STAFF_AND_ABOVE,
              "{\"lineIds\":[\"%s\"],\"takenOut\":true}".formatted(UUID.randomUUID())),
          new Endpoint(
              HttpMethod.PUT, "/api/v1/orders/{orderId}/bill", STAFF_AND_ABOVE, "{\"given\":true}"),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/table-sittings", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/table-sittings/{tableId}",
              STAFF_AND_ABOVE,
              "{\"guests\":2}"),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/locations/{locationId}/table-sittings/{tableId}",
              STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/custom-tenders", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/custom-tenders",
              MANAGERS,
              "{\"tenders\":[]}"),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/card-readers", STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/card-readers",
              MANAGERS,
              "{\"code\":\"apple-pear-plum\",\"label\":\"Front counter\"}"),
          new Endpoint(
              HttpMethod.DELETE,
              "/api/v1/locations/{locationId}/card-readers/{readerId}",
              MANAGERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/menu-items/{itemId}/sold-out",
              STAFF_AND_ABOVE,
              SAMPLE_SOLD_OUT),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/modifier-choices/{choiceId}/sold-out",
              STAFF_AND_ABOVE,
              SAMPLE_SOLD_OUT),
          new Endpoint(
              HttpMethod.POST,
              REVIEWS,
              MANAGERS_AND_OWNERS,
              """
              {"reviewerName": "Ana", "rating": 5, "body": "Great momo.",
               "reviewedAt": "2026-11-01T12:00:00Z", "source": "GOOGLE"}
              """),
          new Endpoint(HttpMethod.GET, REVIEWS + "/{reviewId}", MANAGERS_AND_OWNERS),
          new Endpoint(
              HttpMethod.PATCH,
              REVIEWS + "/{reviewId}",
              MANAGERS_AND_OWNERS,
              """
              {"hidden": true}
              """),
          new Endpoint(HttpMethod.DELETE, REVIEWS + "/{reviewId}", MANAGERS_AND_OWNERS),
          new Endpoint(HttpMethod.GET, PRINTERS, STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.POST,
              PRINTERS,
              MANAGERS_AND_OWNERS,
              "{\"cpuId\": \"60A44C3B0F12\", \"name\": \"Kitchen\", \"role\": \"KITCHEN\"}"),
          new Endpoint(HttpMethod.GET, PRINTERS + "/{printerId}", STAFF_AND_ABOVE),
          new Endpoint(HttpMethod.DELETE, PRINTERS + "/{printerId}", MANAGERS_AND_OWNERS),
          new Endpoint(
              HttpMethod.PUT,
              PRINTERS + "/{printerId}/stations",
              MANAGERS_AND_OWNERS,
              """
              {"stationIds": []}
              """),
          new Endpoint(HttpMethod.POST, PRINTERS + "/{printerId}/test-print", MANAGERS_AND_OWNERS),
          new Endpoint(HttpMethod.POST, PRINTERS + "/{printerId}/claim-code", MANAGERS_AND_OWNERS),
          new Endpoint(
              HttpMethod.POST, PRINTERS + "/{printerId}/broker-login", MANAGERS_AND_OWNERS),
          new Endpoint(
              HttpMethod.POST,
              PRINTERS + "/{printerId}/claim",
              MANAGERS_AND_OWNERS,
              json("code", "48201937")),
          new Endpoint(HttpMethod.GET, PRINT_JOBS, STAFF_AND_ABOVE),
          new Endpoint(
              HttpMethod.POST, PRINT_JOBS, STAFF_AND_ABOVE, json("document", "KITCHEN_TICKET")),
          new Endpoint(HttpMethod.GET, PRINTER_SETTINGS, MANAGERS_AND_OWNERS),
          new Endpoint(
              HttpMethod.PUT,
              PRINTER_SETTINGS,
              MANAGERS_AND_OWNERS,
              """
              {"autoPrint": "ON_PLACED", "customerCopies": 1, "kitchenCopies": 1,
               "charset": "ASCII", "codeTable": 0,
               "receipt": {"headerText": "", "footerText": "", "fullCustomerName": false,
                           "largeItems": false, "hiddenSections": []}}
              """),
          new Endpoint(HttpMethod.GET, LOYALTY + "/settings", MANAGERS),
          new Endpoint(HttpMethod.PUT, LOYALTY + "/settings", OWNERS, LOYALTY_SETTINGS),
          new Endpoint(
              HttpMethod.GET, LOYALTY + "/stats", MANAGERS, "?from=2026-12-01&to=2026-12-02"),
          new Endpoint(HttpMethod.GET, LOYALTY + "/tiers", MANAGERS),
          new Endpoint(HttpMethod.POST, LOYALTY + "/tiers", OWNERS, LOYALTY_TIER),
          new Endpoint(HttpMethod.GET, LOYALTY + "/tiers/{tierId}", MANAGERS),
          new Endpoint(HttpMethod.PUT, LOYALTY + "/tiers/{tierId}", OWNERS, LOYALTY_TIER),
          new Endpoint(HttpMethod.DELETE, LOYALTY + "/tiers/{tierId}", OWNERS),
          new Endpoint(HttpMethod.GET, LOYALTY + "/rewards", MANAGERS),
          new Endpoint(HttpMethod.POST, LOYALTY + "/rewards", OWNERS, LOYALTY_REWARD),
          new Endpoint(HttpMethod.GET, LOYALTY + "/rewards/{rewardId}", MANAGERS),
          new Endpoint(HttpMethod.PUT, LOYALTY + "/rewards/{rewardId}", OWNERS, LOYALTY_REWARD),
          new Endpoint(HttpMethod.DELETE, LOYALTY + "/rewards/{rewardId}", OWNERS),
          new Endpoint(HttpMethod.POST, LOYALTY + "/rewards/{rewardId}/restore", OWNERS),
          new Endpoint(HttpMethod.GET, LOYALTY + "/campaigns", MANAGERS),
          new Endpoint(HttpMethod.POST, LOYALTY + "/campaigns", OWNERS, LOYALTY_CAMPAIGN),
          new Endpoint(HttpMethod.GET, LOYALTY + "/campaigns/{campaignId}", MANAGERS),
          new Endpoint(
              HttpMethod.PUT, LOYALTY + "/campaigns/{campaignId}", OWNERS, LOYALTY_CAMPAIGN),
          new Endpoint(HttpMethod.DELETE, LOYALTY + "/campaigns/{campaignId}", OWNERS),
          new Endpoint(HttpMethod.POST, LOYALTY + "/campaigns/{campaignId}/restore", OWNERS),
          new Endpoint(HttpMethod.GET, LOYALTY + "/program", PUBLIC),
          new Endpoint(HttpMethod.GET, LOYALTY + "/me", CUSTOMERS),
          new Endpoint(HttpMethod.POST, LOYALTY + "/me/join", CUSTOMERS),
          new Endpoint(HttpMethod.POST, LOYALTY + "/me/leave", CUSTOMERS),
          new Endpoint(HttpMethod.PUT, LOYALTY + "/me/birthday", CUSTOMERS, LOYALTY_BIRTHDAY),
          new Endpoint(HttpMethod.GET, LOYALTY + "/me/transactions", CUSTOMERS),
          new Endpoint(HttpMethod.GET, LOYALTY + "/me/rewards", CUSTOMERS),
          new Endpoint(HttpMethod.GET, LOYALTY + "/members", MANAGERS),
          new Endpoint(HttpMethod.GET, LOYALTY + "/members/export", OWNERS),
          new Endpoint(HttpMethod.GET, LOYALTY + "/members/{userId}", MANAGERS),
          new Endpoint(HttpMethod.GET, LOYALTY + "/members/{userId}/transactions", MANAGERS),
          new Endpoint(
              HttpMethod.POST,
              LOYALTY + "/members/{userId}/adjustments",
              MANAGERS,
              LOYALTY_ADJUSTMENT),
          new Endpoint(
              HttpMethod.PUT,
              LOYALTY + "/members/{userId}/tier-override",
              OWNERS,
              LOYALTY_TIER_OVERRIDE),
          new Endpoint(HttpMethod.DELETE, LOYALTY + "/members/{userId}/tier-override", OWNERS),
          new Endpoint(HttpMethod.GET, LOYALTY + "/pending-adjustments", OWNERS),
          new Endpoint(HttpMethod.POST, LOYALTY + "/pending-adjustments/{id}/approve", OWNERS),
          new Endpoint(HttpMethod.POST, LOYALTY + "/pending-adjustments/{id}/decline", OWNERS),
          new Endpoint(HttpMethod.GET, LOYALTY + "/transactions", MANAGERS),
          new Endpoint(HttpMethod.GET, LOYALTY + "/transactions/export", OWNERS),
          new Endpoint(HttpMethod.GET, LOYALTY + "/redemptions", MANAGERS),
          new Endpoint(HttpMethod.GET, LOYALTY + "/redemptions/export", OWNERS),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/payment",
              EnumSet.of(
                  Caller.CUSTOMER, Caller.UNVERIFIED_CUSTOMER, Caller.MANAGER, Caller.OWNER)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/payment/confirmation",
              EnumSet.of(Caller.CUSTOMER, Caller.UNVERIFIED_CUSTOMER, Caller.MANAGER, Caller.OWNER),
              "{\"confirmationToken\":\"ctoken_matrix\"}"),
          new Endpoint(HttpMethod.GET, "/api/v1/locations/{locationId}/saved-cards", CUSTOMERS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/locations/{locationId}/saved-cards/session", CUSTOMERS),
          new Endpoint(
              HttpMethod.POST, "/api/v1/locations/{locationId}/saved-cards/setup", CUSTOMERS),
          new Endpoint(
              HttpMethod.DELETE, "/api/v1/locations/{locationId}/saved-cards/{cardId}", CUSTOMERS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/locations/{locationId}/saved-cards/{cardId}/default",
              CUSTOMERS),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/orders/{orderId}/refunds",
              EnumSet.of(Caller.MANAGER, Caller.OWNER)),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/orders/{orderId}/disputes",
              EnumSet.of(Caller.MANAGER, Caller.OWNER)),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/locations/{locationId}/disputes",
              EnumSet.of(Caller.MANAGER, Caller.OWNER)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/refunds",
              EnumSet.of(Caller.MANAGER, Caller.OWNER),
              "{\"kind\":\"FULL\",\"reason\":\"Cold food\"}"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/{orderId}/refunds/quote",
              EnumSet.of(Caller.MANAGER, Caller.OWNER),
              "{\"kind\":\"FULL\"}"),
          new Endpoint(
              HttpMethod.GET, "/api/v1/payments/flagged", EnumSet.of(Caller.MANAGER, Caller.OWNER)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/payments/{paymentId}/flag-resolution",
              EnumSet.of(Caller.MANAGER, Caller.OWNER),
              "{\"resolution\":\"Refunded the customer\"}"),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/locations/{locationId}/payments/onboarding",
              EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/admin/locations/{locationId}/payments/account",
              EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/admin/locations/{locationId}/payments/overview",
              EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/admin/locations/{locationId}/payments/payouts",
              EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/admin/locations/{locationId}/payments/payouts/{payoutId}",
              EnumSet.of(Caller.OWNER)),
          new Endpoint(HttpMethod.GET, "/api/v1/refunds", EnumSet.of(Caller.MANAGER, Caller.OWNER)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/locations/{locationId}/payments/connect-existing",
              EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/admin/locations/{locationId}/payments/connect-existing/complete",
              EnumSet.of(Caller.OWNER),
              json("state", "matrix-state", "code", "ac_matrix")),
          new Endpoint(
              HttpMethod.POST,
              "/webhooks/stripe/connect",
              PUBLIC,
              json("id", "evt_test", "type", "payment_intent.succeeded")),
          new Endpoint(
              HttpMethod.POST,
              "/webhooks/stripe/platform",
              PUBLIC,
              json("id", "evt_test", "type", "application_fee.created")),
          new Endpoint(
              HttpMethod.POST,
              "/webhooks/doordash/{locationId}",
              PUBLIC,
              json("event_name", "DASHER_PICKED_UP")),
          new Endpoint(HttpMethod.GET, "/api/v1/automatic-discounts", EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/automatic-discounts",
              EnumSet.of(Caller.OWNER),
              SAMPLE_DISCOUNT),
          new Endpoint(
              HttpMethod.GET, "/api/v1/automatic-discounts/{discountId}", EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/automatic-discounts/{discountId}",
              EnumSet.of(Caller.OWNER),
              SAMPLE_DISCOUNT),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/automatic-discounts/{discountId}/archive",
              EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/automatic-discounts/{discountId}/restore",
              EnumSet.of(Caller.OWNER)),
          new Endpoint(HttpMethod.GET, "/api/v1/coupons", EnumSet.of(Caller.OWNER)),
          new Endpoint(HttpMethod.POST, "/api/v1/coupons", EnumSet.of(Caller.OWNER), SAMPLE_COUPON),
          new Endpoint(HttpMethod.GET, "/api/v1/coupons/{couponId}", EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/coupons/{couponId}",
              EnumSet.of(Caller.OWNER),
              SAMPLE_COUPON),
          new Endpoint(
              HttpMethod.POST, "/api/v1/coupons/{couponId}/archive", EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.POST, "/api/v1/coupons/{couponId}/restore", EnumSet.of(Caller.OWNER)),
          new Endpoint(HttpMethod.GET, FEES + "/tiers", OPERATORS),
          new Endpoint(HttpMethod.POST, FEES + "/tiers", BILLING_OPERATORS, FEE_TIER),
          new Endpoint(HttpMethod.PUT, FEES + "/tiers/{id}", BILLING_OPERATORS, FEE_TIER),
          new Endpoint(HttpMethod.GET, FEES + "/processing-rates", OPERATORS),
          new Endpoint(
              HttpMethod.POST, FEES + "/processing-rates", BILLING_OPERATORS, PROCESSING_RATE),
          new Endpoint(
              HttpMethod.PUT, FEES + "/processing-rates/{id}", BILLING_OPERATORS, PROCESSING_RATE),
          new Endpoint(HttpMethod.POST, LOCATION_RATES, BILLING_OPERATORS, PROCESSING_RATE),
          new Endpoint(
              HttpMethod.PUT, LOCATION_RATES + "/{id}", BILLING_OPERATORS, PROCESSING_RATE),
          new Endpoint(HttpMethod.GET, LOCATION_TIERS, OPERATORS),
          new Endpoint(HttpMethod.PUT, LOCATION_TIERS, BILLING_OPERATORS, LOCATION_FEE_TIERS),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/fees",
              OPERATORS),
          new Endpoint(
              HttpMethod.PUT,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/fees",
              BILLING_OPERATORS,
              json("feePayer", "RESTAURANT")),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/fees/history",
              OPERATORS),
          new Endpoint(
              HttpMethod.GET, "/api/v1/locations/{locationId}/fees", EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/locations/{locationId}/fees/surcharge-acknowledgement",
              EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/lookup",
              PUBLIC,
              json("orderNumber", "MS-1", "email", TestData.email())),
          new Endpoint(HttpMethod.GET, "/api/v1/orders/lookup/{token}", PUBLIC),
          new Endpoint(HttpMethod.GET, "/api/v1/orders/lookup/{token}/events", PUBLIC),
          new Endpoint(HttpMethod.POST, "/api/v1/orders/lookup/{token}/payment", PUBLIC),
          new Endpoint(
              HttpMethod.POST,
              "/api/v1/orders/lookup/{token}/payment/confirmation",
              PUBLIC,
              "{\"confirmationToken\":\"ctoken_matrix\"}"),
          new Endpoint(
              HttpMethod.GET, "/api/v1/coupons/{couponId}/stats", EnumSet.of(Caller.OWNER)),
          new Endpoint(HttpMethod.GET, "/api/v1/coupons/{couponId}/uses", EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.GET, "/api/v1/coupons/{couponId}/uses/export", EnumSet.of(Caller.OWNER)),
          new Endpoint(
              HttpMethod.GET, "/api/v1/orders/analytics", EnumSet.of(Caller.MANAGER, Caller.OWNER)),
          new Endpoint(
              HttpMethod.GET,
              "/api/v1/orders/analytics/summary",
              EnumSet.of(Caller.MANAGER, Caller.OWNER)),
          new Endpoint(HttpMethod.GET, INTEGRATIONS, OWNERS),
          new Endpoint(HttpMethod.PUT, INTEGRATIONS + "/{provider}", OWNERS, SAMPLE_INTEGRATION),
          new Endpoint(HttpMethod.DELETE, INTEGRATIONS + "/{provider}", OWNERS),
          new Endpoint(HttpMethod.POST, INTEGRATIONS + "/{provider}/test", OWNERS),
          new Endpoint(HttpMethod.GET, MAIL_ACCOUNT, OWNERS),
          new Endpoint(HttpMethod.PUT, MAIL_ACCOUNT, OWNERS, SAMPLE_MAIL_ACCOUNT),
          new Endpoint(HttpMethod.DELETE, MAIL_ACCOUNT, OWNERS),
          new Endpoint(HttpMethod.POST, MAIL_ACCOUNT + "/test-emails", OWNERS),
          new Endpoint(HttpMethod.GET, AUTOMATIC_EMAILS, OWNERS),
          new Endpoint(
              HttpMethod.PUT, AUTOMATIC_EMAILS + "/{kind}", OWNERS, SAMPLE_AUTOMATIC_EMAIL),
          new Endpoint(
              HttpMethod.POST,
              AUTOMATIC_EMAILS + "/{kind}/preview",
              OWNERS,
              SAMPLE_AUTOMATIC_EMAIL),
          new Endpoint(
              HttpMethod.POST,
              AUTOMATIC_EMAILS + "/{kind}/test-emails",
              OWNERS,
              SAMPLE_AUTOMATIC_EMAIL),
          new Endpoint(HttpMethod.GET, "/api/v1/offer-emails/birthday-treat", PUBLIC),
          new Endpoint(HttpMethod.POST, "/api/v1/offer-emails/links/{token}/stop", PUBLIC),
          new Endpoint(HttpMethod.POST, "/api/v1/offer-emails/links/{token}/restart", PUBLIC),
          new Endpoint(HttpMethod.GET, PRINTER_BROKER, OWNERS),
          new Endpoint(HttpMethod.PUT, PRINTER_BROKER, OWNERS, SAMPLE_BROKER),
          new Endpoint(HttpMethod.DELETE, PRINTER_BROKER, OWNERS),
          new Endpoint(HttpMethod.GET, PLATFORM_INTEGRATIONS, OPERATORS),
          new Endpoint(
              HttpMethod.PUT,
              PLATFORM_INTEGRATIONS + "/{provider}",
              STEPPED_UP_ADMINS,
              SAMPLE_INTEGRATION),
          new Endpoint(HttpMethod.DELETE, PLATFORM_INTEGRATIONS + "/{provider}", STEPPED_UP_ADMINS),
          new Endpoint(
              HttpMethod.POST, PLATFORM_INTEGRATIONS + "/{provider}/test", ADMIN_OPERATORS),
          // Only for an operator administrator working inside the tenant; see INSIDE_THE_ADMIN.
          new Endpoint(HttpMethod.GET, CUSTOMER_ACCOUNT, EnumSet.noneOf(Caller.class)),
          new Endpoint(
              HttpMethod.PATCH,
              CUSTOMER_ACCOUNT,
              EnumSet.noneOf(Caller.class),
              json("name", TestData.fullName())),
          new Endpoint(HttpMethod.DELETE, CUSTOMER_ACCOUNT, EnumSet.noneOf(Caller.class)),
          new Endpoint(
              HttpMethod.POST, CUSTOMER_ACCOUNT + "/password-reset", EnumSet.noneOf(Caller.class)),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/customers", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/customers/{customerId}", MANAGERS),
          new Endpoint(HttpMethod.GET, "/api/v1/admin/customers/export", EnumSet.of(Caller.OWNER)));

  /** The codes the security filters and method security answer with. */
  private static final Set<String> SECURITY_REFUSALS =
      Set.of(
          SecurityErrorCode.UNAUTHENTICATED.name(),
          PlatformErrorCode.ACCESS_DENIED.name(),
          SecurityErrorCode.STEP_UP_REQUIRED.name(),
          SecurityErrorCode.EMAIL_NOT_VERIFIED.name(),
          TenancyErrorCode.TENANT_MISMATCH.name());

  /**
   * Answers that mean the request itself was wrong or broke, not that the caller was let through: a
   * sample body that fails validation, a malformed request or an unexpected error.
   */
  private static final Set<String> REQUEST_PROBLEMS =
      Set.of(
          PlatformErrorCode.VALIDATION_FAILED.name(),
          PlatformErrorCode.MALFORMED_REQUEST.name(),
          PlatformErrorCode.UNSUPPORTED_MEDIA_TYPE.name(),
          PlatformErrorCode.INTERNAL_ERROR.name());

  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private UserRepository users;
  @Autowired private OperatorRepository operators;
  @Autowired private OperatorAccessSessionRepository accessSessions;
  @Autowired private DeviceRepository devices;
  @Autowired private SchemaOwner schemaOwner;

  @MockitoBean private CompromisedPasswordChecker compromisedPasswords;

  @Autowired
  @Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping handlers;

  private String slug;
  private UUID tenantId;

  @BeforeAll
  void createTenant() {
    slug = "t-" + UUID.randomUUID();
    tenantId = UUID.randomUUID();
    JdbcClient.create(dataSource)
        .sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(tenantId, slug, slug)
        .update();
  }

  /**
   * Removes the sample fee tier, which more than one operator role now creates. A second identical
   * tier breaks the tiers' unique key, which is not what this test is about.
   */
  @AfterEach
  void removeSampleFeeTiers() {
    JdbcClient.create(dataSource)
        .sql("delete from platform_fee_tiers where effective_from >= ?")
        .param(OffsetDateTime.parse("2090-01-01T00:00:00Z"))
        .update();
  }

  @BeforeEach
  void acceptEveryPassword() {
    given(compromisedPasswords.check(any())).willReturn(new CompromisedPasswordDecision(false));
  }

  Stream<Arguments> cases() {
    return MATRIX.stream()
        .flatMap(endpoint -> Arrays.stream(Caller.values()).map(c -> Arguments.of(endpoint, c)));
  }

  @ParameterizedTest(name = "{0} as {1}")
  @MethodSource("cases")
  void caller_isLetThroughOnlyWhenTheMatrixSaysSo(Endpoint endpoint, Caller caller)
      throws Exception {
    MockHttpServletResponse response =
        mvc.perform(call(endpoint, caller)).andReturn().getResponse();
    String answer = response.getStatus() + " " + code(response);

    if (endpoint.allowed().contains(caller)) {
      assertThat(SECURITY_REFUSALS)
          .as("%s as %s should be let through, got %s", endpoint, caller, answer)
          .doesNotContain(code(response));
      assertThat(REQUEST_PROBLEMS)
          .as(
              "%s as %s should reach the handler with a valid sample body, got %s",
              endpoint, caller, answer)
          .doesNotContain(code(response));
    } else {
      assertThat(SECURITY_REFUSALS)
          .as("%s as %s should be refused, got %s", endpoint, caller, answer)
          .contains(code(response));
      assertThat(response.getStatus())
          .as(
              "%s as %s should be refused with %s, got %s",
              endpoint, caller, refusalStatus(endpoint, caller), answer)
          .isEqualTo(refusalStatus(endpoint, caller));
      if (caller == Caller.UNVERIFIED_CUSTOMER && endpoint.allowed().contains(Caller.CUSTOMER)) {
        assertThat(code(response))
            .as("%s as %s should be told to confirm the email, got %s", endpoint, caller, answer)
            .isEqualTo(SecurityErrorCode.EMAIL_NOT_VERIFIED.name());
      }
    }
  }

  static Stream<Arguments> staffRoleCases() {
    return Stream.of(Caller.STAFF, Caller.MANAGER, Caller.OWNER)
        .flatMap(caller ->
            Stream.of(Role.STAFF, Role.MANAGER, Role.OWNER)
                .map(role -> Arguments.of(caller, role)));
  }

  /**
   * Who gives a person which staff role, by every route: an invitation, a role change and enabling
   * a disabled account (KAN-336). The answer depends on the body and on the caller's own row, so
   * the callers here are real accounts, unlike those above.
   */
  @ParameterizedTest(name = "{0} gives {1}")
  @MethodSource("staffRoleCases")
  void staffRole_isGivenOnlyByCallersWhoMay(Caller caller, Role role) throws Exception {
    boolean allowed = caller == Caller.OWNER || (caller == Caller.MANAGER && role == Role.STAFF);
    String token =
        tokens
            .issueForTenant(
                TokenAudience.STAFF,
                saveUser(Role.valueOf(caller.name()), false),
                tenantId,
                List.of(caller.name()),
                true)
            .value();
    UUID staff = saveUser(Role.STAFF, false);
    UUID disabled = saveUser(role, true);

    for (Endpoint route :
        List.of(
            new Endpoint(
                HttpMethod.POST,
                "/api/v1/admin/users/invitations",
                MANAGERS,
                json("email", TestData.email(), "name", "Ana", "role", role.name())),
            new Endpoint(
                HttpMethod.PUT,
                "/api/v1/admin/users/%s/role".formatted(staff),
                MANAGERS,
                json("role", role.name())),
            new Endpoint(
                HttpMethod.PUT,
                "/api/v1/admin/users/%s/status".formatted(disabled),
                MANAGERS,
                json("status", "ACTIVE")))) {
      int answer =
          mvc.perform(
                  request(route.method(), route.path())
                      .header("X-Tenant", slug)
                      .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(route.body()))
              .andReturn()
              .getResponse()
              .getStatus();
      assertThat(answer / 100 == 2).as("%s: %s", route, answer).isEqualTo(allowed);
      if (!allowed) {
        assertThat(answer).as("%s", route).isEqualTo(403);
      }
    }
  }

  /** Saves an account with a confirmed email in the matrix's tenant. */
  @SuppressWarnings("try")
  private UUID saveUser(Role role, boolean disabled) {
    User user = new User(TestData.email(), "{noop}unused", TestData.fullName(), role);
    user.markEmailVerified(Instant.now());
    if (disabled) {
      user.disable();
    }
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return users.saveAndFlush(user).getId();
    }
  }

  /**
   * Calls every endpoint as an operator working inside the tenant (KAN-349). The account and the
   * session are real, because both are read on every request.
   */
  @ParameterizedTest(name = "{0} operator inside a tenant")
  @EnumSource(OperatorRole.class)
  void operatorInsideTenant_reachesOnlyWhatIsListed(OperatorRole role) throws Exception {
    UUID operatorId =
        operators
            .saveAndFlush(new Operator(TestData.email(), "{noop}unused", TestData.fullName(), role))
            .getId();
    Set<String> reached = new TreeSet<>();
    try {
      for (Endpoint endpoint : MATRIX) {
        MockHttpServletRequestBuilder request =
            call(endpoint, Caller.ANONYMOUS).header(OperatorAccessAudit.REASON_HEADER, "Matrix");
        MockHttpServletResponse response =
            mvc.perform(bearer(request, insideTenant(operatorId, role, Instant.now())))
                .andReturn()
                .getResponse();
        String answer = response.getStatus() + " " + code(response);
        if (!SECURITY_REFUSALS.contains(code(response))) {
          assertThat(REQUEST_PROBLEMS)
              .as("%s: %s", endpoint, answer)
              .doesNotContain(code(response));
          reached.add(endpoint.toString());
        } else {
          assertThat(answer)
              .as("%s", endpoint)
              .isEqualTo(
                  endpoint.path().startsWith(PLATFORM_PREFIX)
                      ? "401 " + SecurityErrorCode.UNAUTHENTICATED.name()
                      : "403 " + PlatformErrorCode.ACCESS_DENIED.name());
        }
      }
    } finally {
      removeOperator(operatorId);
    }

    assertThat(reached)
        .isEqualTo(
            switch (role) {
              case SUPPORT -> INSIDE_AS_SUPPORT;
              case BILLING -> INSIDE_AS_BILLING;
              case ADMIN -> INSIDE_AS_ADMIN;
            });
  }

  /**
   * Calls every endpoint as a paired device (KAN-362), at its own location and at another. The
   * device is real, because its pairing is read on every request.
   */
  @ParameterizedTest(name = "{0} device")
  @EnumSource(DeviceKind.class)
  void pairedDevice_reachesOnlyWhatItsKindLists(DeviceKind kind) throws Exception {
    UUID locationId = TestLocations.insert(schemaOwner.jdbc(), tenantId);
    UUID deviceId = saveDevice(locationId, kind);
    IssuedAccessToken token = tokens.issueForDevice(deviceId, tenantId, locationId, kind);

    assertThat(reachedAt(locationId, token))
        .isEqualTo(
            switch (kind) {
              case TILL -> AS_TILL;
              case KITCHEN -> AS_KITCHEN_SCREEN;
              case TILL_LINK -> AS_TILL_LINK;
              case ORDER_READER -> AS_ORDER_READER;
            });
  }

  /** Calls every endpoint with the token a person got for their PIN on a till (KAN-363). */
  @ParameterizedTest(name = "{0} on a till")
  @EnumSource(
      value = Role.class,
      names = {"STAFF", "MANAGER", "OWNER"})
  void personOnTill_reachesOnlyTheTillsList(Role role) throws Exception {
    UUID locationId = TestLocations.insert(schemaOwner.jdbc(), tenantId);
    UUID userId = saveUser(role, false);
    TestStaff.assign(schemaOwner.jdbc(), tenantId, userId, locationId);
    IssuedAccessToken token =
        tokens.issueForStaffOnDevice(
            userId, tenantId, role.name(), 0, saveDevice(locationId, DeviceKind.TILL), locationId);

    assertThat(reachedAt(locationId, token)).isEqualTo(WITH_PIN);
  }

  /** What a token opens at its device's location, after checking that it opens no other one. */
  private Set<String> reachedAt(UUID locationId, IssuedAccessToken token) throws Exception {
    Set<String> reached = new TreeSet<>();
    for (Endpoint endpoint : MATRIX) {
      String here = endpoint.path().replace("{locationId}", locationId.toString());
      Endpoint atItsLocation =
          new Endpoint(endpoint.method(), here, endpoint.allowed(), endpoint.body());
      if (isLetThrough(atItsLocation, token)) {
        reached.add(endpoint.toString());
      }
      if (!here.equals(endpoint.path())) {
        assertThat(isLetThrough(endpoint, token)).as("%s elsewhere", endpoint).isFalse();
      }
    }
    return reached;
  }

  private boolean isLetThrough(Endpoint endpoint, IssuedAccessToken token) throws Exception {
    MockHttpServletResponse response =
        mvc.perform(bearer(call(endpoint, Caller.ANONYMOUS), token)).andReturn().getResponse();
    String answer = response.getStatus() + " " + code(response);
    if (SECURITY_REFUSALS.contains(code(response))) {
      assertThat(answer)
          .as("%s", endpoint)
          .isEqualTo(
              endpoint.path().startsWith(PLATFORM_PREFIX)
                  ? "401 " + SecurityErrorCode.UNAUTHENTICATED.name()
                  : "403 " + PlatformErrorCode.ACCESS_DENIED.name());
      return false;
    }
    assertThat(REQUEST_PROBLEMS).as("%s: %s", endpoint, answer).doesNotContain(code(response));
    return true;
  }

  @SuppressWarnings("try")
  private UUID saveDevice(UUID locationId, DeviceKind kind) {
    UUID managerId = saveUser(Role.MANAGER, false);
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      User manager = users.findById(managerId).orElseThrow();
      return devices
          .saveAndFlush(new Device(locationId, kind.name(), kind, TestData.hex(64), manager))
          .getId();
    }
  }

  /** The session is an hour long, so what moves money or deletes asks for a code again. */
  @Test
  void operatorInsideTenant_withOldCode_entersOneBeforeSensitiveRequests() throws Exception {
    UUID operatorId =
        operators
            .saveAndFlush(
                new Operator(
                    TestData.email(), "{noop}unused", TestData.fullName(), OperatorRole.ADMIN))
            .getId();
    Instant tooLongAgo =
        Instant.now().minus(SecurityConfiguration.STEP_UP_WINDOW).minus(Duration.ofMinutes(1));
    Set<String> asked = new TreeSet<>();
    try {
      for (Endpoint endpoint : MATRIX) {
        MockHttpServletRequestBuilder request =
            call(endpoint, Caller.ANONYMOUS).header(OperatorAccessAudit.REASON_HEADER, "Matrix");
        MockHttpServletResponse response =
            mvc.perform(bearer(request, insideTenant(operatorId, OperatorRole.ADMIN, tooLongAgo)))
                .andReturn()
                .getResponse();
        if (SecurityErrorCode.STEP_UP_REQUIRED.name().equals(code(response))) {
          asked.add(endpoint.toString());
        }
      }
    } finally {
      removeOperator(operatorId);
    }

    assertThat(asked).isEqualTo(INSIDE_WITH_FRESH_CODE);
  }

  /** A token of a new session, since one of the endpoints ends the session it is called with. */
  private IssuedAccessToken insideTenant(
      UUID operatorId, OperatorRole role, Instant codeEnteredAt) {
    Instant ends = Instant.now().plus(Duration.ofHours(1));
    UUID session =
        accessSessions.saveAndFlush(new OperatorAccessSession(operatorId, tenantId, ends)).getId();
    return tokens.issueForOperatorAccess(
        operatorId,
        tenantId,
        Stream.concat(role.tokenRoles().stream(), Stream.of("OWNER")).toList(),
        new OperatorAccessGrant(session, codeEnteredAt, ends, 0));
  }

  private void removeOperator(UUID operatorId) {
    schemaOwner
        .jdbc()
        .sql("delete from platform_operators where id = ?")
        .param(operatorId)
        .update();
  }

  @Test
  void matrix_listsEveryEndpoint() {
    Set<String> served = new TreeSet<>();
    handlers
        .getHandlerMethods()
        .forEach((info, method) -> {
          if (!method.getBeanType().getPackageName().startsWith("dev.manish.dishpatch")) {
            return;
          }
          for (String path : info.getPatternValues()) {
            for (var verb : info.getMethodsCondition().getMethods()) {
              served.add(verb.name() + " " + path);
            }
          }
        });
    Set<String> listed = new TreeSet<>();
    MATRIX.forEach(endpoint -> listed.add(endpoint.toString()));

    assertThat(listed).as("Add each new endpoint to the matrix").isEqualTo(served);
  }

  @Test
  void matrix_givesEveryBodyEndpointSampleBody() {
    Set<String> readBody = new TreeSet<>();
    handlers
        .getHandlerMethods()
        .forEach((info, method) -> {
          boolean readsBody =
              Arrays.stream(method.getMethodParameters())
                  .anyMatch(parameter -> parameter.hasParameterAnnotation(RequestBody.class));
          if (readsBody) {
            for (String path : info.getPatternValues()) {
              for (var verb : info.getMethodsCondition().getMethods()) {
                readBody.add(verb.name() + " " + path);
              }
            }
          }
        });
    Set<String> withSample = new TreeSet<>();
    MATRIX.stream()
        .filter(endpoint -> endpoint.body() != null && endpoint.method() != HttpMethod.GET)
        .forEach(endpoint -> withSample.add(endpoint.toString()));

    assertThat(withSample)
        .as("Give each endpoint that reads a body a sample body that passes validation")
        .isEqualTo(readBody);
  }

  /** Every caller that holds an operator token, signed in fully or not. */
  private static Set<Caller> operatorCallers() {
    return union(EnumSet.of(Caller.OPERATOR_PASSWORD_STEP), SIGNED_IN_OPERATORS);
  }

  private static <T> Set<T> union(Set<T> first, Set<T> second) {
    Set<T> both = new HashSet<>(first);
    both.addAll(second);
    return both;
  }

  /** An operator token for a role, with the code entered the given minutes ago. */
  private IssuedAccessToken operatorToken(OperatorRole role, long minutesSinceCode) {
    return tokens.issueForOperator(
        UUID.randomUUID(),
        role.tokenRoles(),
        Instant.now().minus(Duration.ofMinutes(minutesSinceCode)));
  }

  /**
   * The status a refused caller gets: 401 when the caller holds no token this route accepts
   * (anonymous, an operator token on a tenant route, a tenant token on a platform route), and 403
   * when a signed-in caller's token fits the route but lacks the role.
   */
  private static int refusalStatus(Endpoint endpoint, Caller caller) {
    boolean platformRoute = endpoint.path().startsWith(PLATFORM_PREFIX);
    boolean operator = operatorCallers().contains(caller);
    if (caller == Caller.ANONYMOUS || platformRoute != operator) {
      return 401;
    }
    return 403;
  }

  /**
   * The path with each {@code {variable}} filled in: today's date in UTC, the zone the
   * application's clocks use, for a variable named like a date, a provider, channel, paid extra,
   * automatic email or printer CPU id for one named so, and a random id otherwise, so the request
   * reaches the security rules and the handler.
   */
  private static String concrete(String path) {
    Matcher variable = PATH_VARIABLE.matcher(path);
    StringBuilder filled = new StringBuilder();
    while (variable.find()) {
      String name = variable.group(1).toLowerCase(Locale.ROOT);
      String value =
          name.contains("date")
              ? LocalDate.now(ZoneOffset.UTC).toString()
              : "provider".equals(name)
                  ? IntegrationProvider.DOORDASH.name()
                  : path.startsWith(AUTOMATIC_EMAILS)
                      ? EmailKind.WIN_BACK.name()
                      : "channel".equals(name)
                          ? OrderChannel.DOORDASH.name()
                          : "extra".equals(name)
                              ? (path.contains("{locationId}") ? Extra.TILL : Extra.CUSTOMER_APP)
                                  .name()
                              : "cpuid".equals(name)
                                  ? "60A44C3B0F12"
                                  : UUID.randomUUID().toString();
      variable.appendReplacement(filled, value);
    }
    return variable.appendTail(filled).toString();
  }

  private MockHttpServletRequestBuilder call(Endpoint endpoint, Caller caller) {
    // Path variables get random ids: the security rules decide before any lookup.
    String path = endpoint.path().replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
    MockHttpServletRequestBuilder request =
        request(endpoint.method(), concrete(endpoint.path()) + query(endpoint))
            .header("X-Tenant", slug);
    if (endpoint.method() != HttpMethod.GET) {
      boolean patch = endpoint.method() == HttpMethod.PATCH;
      request
          .contentType(
              patch
                  ? MediaType.valueOf("application/merge-patch+json")
                  : MediaType.APPLICATION_JSON)
          .header(HttpHeaders.IF_MATCH, "\"0\"")
          .content(endpoint.body() == null ? "" : endpoint.body());
    }
    return switch (caller) {
      case ANONYMOUS -> request.with(csrf());
      case OPERATOR_SUPPORT -> bearer(request, operatorToken(OperatorRole.SUPPORT, 0));
      case OPERATOR_BILLING -> bearer(request, operatorToken(OperatorRole.BILLING, 0));
      case OPERATOR_ADMIN -> bearer(request, operatorToken(OperatorRole.ADMIN, 0));
      case OPERATOR_ADMIN_OLD_CODE ->
          bearer(
              request,
              operatorToken(
                  OperatorRole.ADMIN, SecurityConfiguration.STEP_UP_WINDOW.toMinutes() + 1));
      case OPERATOR_PASSWORD_STEP ->
          bearer(
              request, tokens.issueForOperatorPasswordStep(UUID.randomUUID(), UUID.randomUUID()));
      case CUSTOMER ->
          bearer(
              request,
              tokens.issueForTenant(
                  TokenAudience.CUSTOMER, UUID.randomUUID(), tenantId, List.of("CUSTOMER"), true));
      case UNVERIFIED_CUSTOMER ->
          bearer(
              request,
              tokens.issueForTenant(
                  TokenAudience.CUSTOMER, UUID.randomUUID(), tenantId, List.of("CUSTOMER"), false));
      case STAFF, MANAGER, OWNER ->
          bearer(
              request,
              tokens.issueForTenant(
                  TokenAudience.STAFF, UUID.randomUUID(), tenantId, List.of(caller.name()), true));
    };
  }

  /** The query string a GET endpoint needs to pass validation, or none. */
  private static String query(Endpoint endpoint) {
    return endpoint.method() == HttpMethod.GET
            && endpoint.body() != null
            && endpoint.body().startsWith("?")
        ? endpoint.body()
        : "";
  }

  private static String code(MockHttpServletResponse response) throws Exception {
    String body = response.getContentAsString();
    if (body.isEmpty() || !body.startsWith("{")) {
      return "";
    }
    JsonNode code = JsonMapper.shared().readTree(body).get("code");
    return code == null ? "" : code.asString();
  }

  private static MockHttpServletRequestBuilder bearer(
      MockHttpServletRequestBuilder request, IssuedAccessToken token) {
    return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token.value());
  }

  /** A JSON object from alternating names and string values. */
  private static String json(String... namesAndValues) {
    var object = JsonMapper.shared().createObjectNode();
    for (int i = 0; i < namesAndValues.length; i += 2) {
      object.put(namesAndValues[i], namesAndValues[i + 1]);
    }
    return object.toString();
  }

  /**
   * One endpoint, the callers it lets through and a sample body for it.
   *
   * @param method the HTTP method
   * @param path the path pattern as the handler mapping lists it
   * @param allowed the callers the security rules let through
   * @param body a request body that passes validation, as JSON text (a text block suits nested
   *     bodies; {@link #json} builds flat ones); for a GET, a query string starting with {@code ?}
   *     that the endpoint needs; or {@code null} when the endpoint reads neither
   */
  record Endpoint(HttpMethod method, String path, Set<Caller> allowed, String body) {

    Endpoint(HttpMethod method, String path, Set<Caller> allowed) {
      this(method, path, allowed, null);
    }

    @Override
    public String toString() {
      return method.name() + " " + path;
    }
  }
}
