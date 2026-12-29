package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import com.stripe.net.RequestOptions;
import com.stripe.param.ConfirmationTokenCreateParams;
import dev.manish.dishpatch.printing.infrastructure.FakePrinter;
import dev.manish.dishpatch.support.AuthenticatorApp;
import dev.manish.dishpatch.support.TestData;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The staging check (KAN-201): after each staging deploy, drives the deployed API over real HTTP
 * the way the UI would, from a new restaurant to an order printed in its kitchen. Every answer is
 * checked against the commit's OpenAPI document, as in the e2e tests.
 *
 * <p>It runs only where {@code STAGING_URL} is set, on the staging runner (see
 * docs/operations/staging-check.md for the variables and the staging setup it needs). Its name
 * matches neither the unit nor the integration test pattern, so ordinary builds never run it.
 */
@EnabledIfEnvironmentVariable(named = StagingSettings.URL_KEY, matches = ".+")
class StagingApiCheck {

  private static final Pattern TOKEN_PARAM = Pattern.compile("\\?token=([A-Za-z0-9_-]+)");
  private static final Pattern CLAIM_CODE = Pattern.compile("\\b([0-9]{8})\\b");
  private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";
  private static final Duration PAYMENT_WAIT = Duration.ofMinutes(2);
  private static final Duration PRINT_WAIT = Duration.ofMinutes(2);
  private static final String HEALTHY_PRINTER_STATE = "9800";

  private static StagingSettings settings;
  private static RestTestClient client;
  private static MailpitInbox inbox;
  private static String stamp;

  @BeforeAll
  static void connect() {
    settings = StagingSettings.from(System.getenv());
    client =
        RestTestClient.bindToServer(new JdkClientHttpRequestFactory())
            .baseUrl(settings.baseUrl().toString())
            .build();
    inbox = new MailpitInbox(settings.mailpitUrl());
    stamp =
        DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
            .withZone(ZoneOffset.UTC)
            .format(Instant.now());
  }

  /** An operator onboards a new restaurant, its owner joins from the email, and it is put away. */
  @Test
  void operator_onboardsRestaurant_andItsOwnerJoins() {
    ApiSession operator = browser(settings.tenantSlug());
    operator.useAuthenticator(new AuthenticatorApp(settings.operatorTotpKey()));
    operator.signInAsOperator(settings.operatorEmail(), settings.operatorPassword());

    String slug = "staging-check-%s".formatted(stamp);
    String tenantId =
        json(operator
                .post(
                    "/api/v1/platform/tenants",
                    Map.of("slug", slug, "name", "Staging check %s".formatted(stamp)))
                .expectStatus()
                .isCreated())
            .get("id")
            .asString();
    String platform = "/api/v1/platform/tenants/%s".formatted(tenantId);
    try {
      String ownerEmail = "owner-%s@staging-check.example".formatted(stamp);
      operator
          .post(
              "%s/members/invitations".formatted(platform),
              Map.of("email", ownerEmail, "name", "Staging Owner", "role", "OWNER"))
          .expectStatus()
          .isCreated();
      String location =
          json(operator
                  .post("%s/locations".formatted(platform), location("check"))
                  .expectStatus()
                  .isCreated())
              .get("id")
              .asString();

      String token =
          MailpitInbox.find(
              TOKEN_PARAM, inbox.await(ownerEmail, "You're invited to join the team"));
      ApiSession owner = browser(slug);
      String ownerPassword = TestData.password();
      owner
          .post("/api/v1/auth/password/reset", Map.of("token", token, "password", ownerPassword))
          .expectStatus()
          .isNoContent();
      owner.signIn(ownerEmail, ownerPassword);
      owner
          .get("/api/v1/admin/locations")
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.content[0].id")
          .isEqualTo(location);
    } finally {
      // Each run makes a restaurant; suspending it keeps staging's storefronts to the real ones.
      String version = etag(operator.get(platform).expectStatus().isOk());
      operator
          .send(
              HttpMethod.POST,
              "%s/suspend".formatted(platform),
              null,
              headers -> headers.set(HttpHeaders.IF_MATCH, version))
          .expectStatus()
          .isOk();
    }
  }

  /**
   * A customer signs up, orders and pays by test card at the rehearsal restaurant; the order is
   * accepted automatically, staff start it, and the kitchen ticket prints on a printer connected
   * over TLS.
   */
  @Test
  void customer_ordersAndPays_andTheKitchenTicketPrints() throws StripeException {
    StagingSettings.Printer printerSettings = settings.printer();
    final String cpuId = printerSettings.cpuId();
    UUID location = settings.locationId();
    ApiSession owner = browser(settings.tenantSlug());
    owner.signIn(settings.ownerEmail(), settings.ownerPassword());
    openAllWeek(owner, location);
    printKitchenTicketsOnAccept(owner, location);

    try (FakePrinter printer =
        new FakePrinter(
            new FakePrinter.Broker(
                printerSettings.host(), printerSettings.port(), printerSettings.password(), true),
            cpuId,
            (n, ticket) -> List.of(received(cpuId, ticket), printed(cpuId, ticket)))) {
      printer.heartbeat(HEALTHY_PRINTER_STATE);
      claimPrinter(owner, location, printer, cpuId);

      Item item = addItem(owner, location);
      try {
        ApiSession customer = signUpCustomer();
        customer
            .get("/api/v1/locations/%s/menu".formatted(location))
            .expectStatus()
            .isOk()
            .expectBody()
            .jsonPath("$.categories[*].items[?(@.id == '%s')].available".formatted(item.id()))
            .isEqualTo(List.of(true));

        String card = enterTestCard(customer, location);
        String orderId = placeOrder(customer, location, item.id());
        pay(customer, orderId, card);
        awaitPaid(customer, orderId);

        printer.heartbeat(HEALTHY_PRINTER_STATE);
        // The payment accepted the order (KAN-306), so staff only start it.
        move(owner, orderId, "PREPARING");
        awaitKitchenTicketPrinted(owner, location, orderId);
      } finally {
        owner
            .send(
                HttpMethod.POST,
                "/api/v1/menu/items/%s/archive".formatted(item.id()),
                null,
                headers -> headers.set(HttpHeaders.IF_MATCH, item.etag()))
            .expectStatus()
            .isOk();
      }
    }
  }

  /** Opens the location around the clock, so the check can order at any hour. */
  private static void openAllWeek(ApiSession owner, UUID location) {
    String path = "/api/v1/admin/locations/%s".formatted(location);
    String etag = etag(owner.get(path).expectStatus().isOk());
    List<Map<String, String>> windows =
        Arrays.stream(DayOfWeek.values())
            .map(day -> Map.of("day", day.name(), "opensAt", "00:00:00", "closesAt", "00:00:00"))
            .toList();
    owner
        .send(
            HttpMethod.PUT,
            "%s/hours".formatted(path),
            Map.of("windows", windows),
            headers -> headers.set(HttpHeaders.IF_MATCH, etag))
        .expectStatus()
        .isOk();
  }

  /** Prints one kitchen ticket when an order is accepted, keeping the other print settings. */
  private static void printKitchenTicketsOnAccept(ApiSession owner, UUID location) {
    String path = "/api/v1/locations/%s/printer-settings".formatted(location);
    EntityExchangeResult<byte[]> read =
        owner.get(path).expectStatus().isOk().expectBody().returnResult();
    ObjectNode document = (ObjectNode) JsonMapper.shared().readTree(read.getResponseBody());
    document.put("autoPrint", "ON_ACCEPTED");
    document.put("kitchenCopies", 1);
    owner
        .send(
            HttpMethod.PUT,
            path,
            document,
            headers -> headers.set(HttpHeaders.IF_MATCH, read.getResponseHeaders().getETag()))
        .expectStatus()
        .isOk();
  }

  /** Adds the test printer if it is new, and claims it with the code it prints if unclaimed. */
  private static void claimPrinter(
      ApiSession owner, UUID location, FakePrinter printer, String cpuId) {
    String printers = "/api/v1/locations/%s/printers".formatted(location);
    Optional<JsonNode> existing =
        stream(
                json(owner.get("%s?size=100".formatted(printers)).expectStatus().isOk())
                    .path("content"))
            .filter(p -> cpuId.equals(p.path("cpuId").asString()))
            .findFirst();
    if (existing.isPresent() && existing.get().path("claimed").asBoolean()) {
      return;
    }
    String printerId;
    if (existing.isPresent()) {
      printerId = existing.get().path("id").asString();
      owner
          .post("%s/%s/claim-code".formatted(printers, printerId), null)
          .expectStatus()
          .isAccepted();
    } else {
      // Adding a printer prints its claim code on it.
      printerId =
          json(owner
                  .post(
                      printers,
                      Map.of("cpuId", cpuId, "name", "Staging check printer", "role", "KITCHEN"))
                  .expectStatus()
                  .isCreated())
              .path("id")
              .asString();
    }
    String code =
        Awaitility.await("the claim code page on the test printer")
            .atMost(PRINT_WAIT)
            .until(() -> claimCode(printer.jobs()), Optional::isPresent)
            .orElseThrow();
    owner
        .post("%s/%s/claim".formatted(printers, printerId), Map.of("code", code))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.claimed")
        .isEqualTo(true);
  }

  /** The code on the newest claim code page the printer received, if any. */
  static Optional<String> claimCode(List<FakePrinter.Job> jobs) {
    return jobs.reversed().stream()
        .map(job ->
            new String(HexFormat.of().parseHex(job.contentHex()), StandardCharsets.ISO_8859_1))
        .filter(page -> page.contains("PRINTER CODE"))
        .map(page -> CLAIM_CODE.matcher(page))
        .filter(java.util.regex.Matcher::find)
        .map(matcher -> matcher.group(1))
        .findFirst();
  }

  private record Item(String id, String etag) {}

  /** Adds an item of this run to the location's own menu. */
  private static Item addItem(ApiSession owner, UUID location) {
    String category =
        json(owner
                .post(
                    "/api/v1/menu/categories",
                    Map.of("name", "Staging check %s".formatted(stamp), "locationId", location))
                .expectStatus()
                .isCreated())
            .get("id")
            .asString();
    EntityExchangeResult<byte[]> created =
        owner
            .post(
                "/api/v1/menu/items",
                Map.of(
                    "categoryId",
                    category,
                    "locationId",
                    location,
                    "name",
                    "Staging momo %s".formatted(stamp),
                    "price",
                    "9.00"))
            .expectStatus()
            .isCreated()
            .expectBody()
            .returnResult();
    return new Item(
        JsonMapper.shared().readTree(created.getResponseBody()).get("id").asString(),
        created.getResponseHeaders().getETag());
  }

  /** A browser at a restaurant, which passes staging's bot check. */
  private static ApiSession browser(String tenantSlug) {
    ApiSession session = new ApiSession(client, tenantSlug);
    session.useTurnstileToken(settings.turnstileResponse());
    return session;
  }

  /** Signs a new customer up, verifies their email from the inbox and signs them in. */
  private static ApiSession signUpCustomer() {
    String email = "customer-%s@staging-check.example".formatted(stamp);
    String password = TestData.password();
    ApiSession customer = browser(settings.tenantSlug());
    customer
        .post(
            "/api/v1/auth/register",
            Map.of("email", email, "password", password, "name", "Staging Customer"))
        .expectStatus()
        .isAccepted();
    String token = MailpitInbox.find(TOKEN_PARAM, inbox.await(email, "Confirm your email address"));
    customer.post("/api/v1/auth/email/verify", Map.of("token", token)).expectStatus().isNoContent();
    // The verified claim is in the next access token, so sign in after verifying.
    customer.signIn(email, password);
    return customer;
  }

  private static String placeOrder(ApiSession customer, UUID location, String itemId) {
    JsonNode order =
        json(
            customer
                .send(
                    HttpMethod.POST,
                    "/api/v1/locations/%s/orders".formatted(location),
                    Map.of(
                        "fulfillment", "PICKUP",
                        "paymentMethod", "ONLINE",
                        "lines", List.of(Map.of("itemId", itemId, "quantity", 1))),
                    headers -> headers.set(IDEMPOTENCY_HEADER, UUID.randomUUID().toString()))
                .expectStatus()
                .isCreated());
    assertThat(order.path("status").asString()).isEqualTo("PENDING");
    assertThat(order.path("payment").asString()).isEqualTo("AWAITING_CARD_PAYMENT");
    return order.path("id").asString();
  }

  /**
   * Makes a confirmation token of Stripe's test Visa before there is an order, as the checkout page
   * does with Stripe.js, from what the public location says (KAN-338).
   */
  private static String enterTestCard(ApiSession customer, UUID location) throws StripeException {
    JsonNode card =
        json(customer.get("/api/v1/locations/%s".formatted(location)).expectStatus().isOk())
            .path("cardPayment");
    assertThat(card.path("publishableKey").asString()).startsWith("pk_test_");
    return new StripeClient(settings.stripeApiKey())
        .v1()
        .testHelpers()
        .confirmationTokens()
        .create(
            ConfirmationTokenCreateParams.builder()
                .setPaymentMethod("pm_card_visa")
                .setReturnUrl("https://staging-check.example/paid")
                .build(),
            RequestOptions.builder()
                .setStripeAccount(card.path("stripeAccount").asString())
                .build())
        .getId();
  }

  private static void pay(ApiSession customer, String orderId, String confirmationToken) {
    customer
        .post(
            "/api/v1/orders/%s/payment/confirmation".formatted(orderId),
            Map.of("confirmationToken", confirmationToken))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("SUCCEEDED");
  }

  /** The order is paid once Stripe's payment_intent.succeeded event reaches staging. */
  private static void awaitPaid(ApiSession customer, String orderId) {
    Awaitility.await(
            "order %s to be paid; staging must receive Stripe Connect events (staging-check.md)"
                .formatted(orderId))
        .atMost(PAYMENT_WAIT)
        .pollInterval(Duration.ofSeconds(3))
        // A brief error while staging settles after a deploy is retried until the time is up.
        .ignoreExceptions()
        .until(
            () ->
                json(customer.get("/api/v1/orders/%s".formatted(orderId)).expectStatus().isOk())
                    .path("payment")
                    .asString(),
            "PAID"::equals);
  }

  /** Moves the order with the version just read, as a staff screen does. */
  private static void move(ApiSession staff, String orderId, String status) {
    String path = "/api/v1/orders/%s".formatted(orderId);
    String etag = etag(staff.get(path).expectStatus().isOk());
    staff
        .send(
            HttpMethod.PATCH,
            "%s/status".formatted(path),
            Map.of("status", status),
            headers -> headers.set(HttpHeaders.IF_MATCH, etag))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo(status);
  }

  private static void awaitKitchenTicketPrinted(ApiSession staff, UUID location, String orderId) {
    String path = "/api/v1/locations/%s/orders/%s/print-jobs".formatted(location, orderId);
    Awaitility.await("the kitchen ticket for order %s to print".formatted(orderId))
        .atMost(PRINT_WAIT)
        .pollInterval(Duration.ofSeconds(3))
        // A brief error while staging settles after a deploy is retried until the time is up.
        .ignoreExceptions()
        .until(() ->
            stream(json(staff.get(path).expectStatus().isOk()).path("content"))
                .anyMatch(job ->
                    "KITCHEN_TICKET".equals(job.path("document").asString())
                        && "PRINTED".equals(job.path("outcome").asString())));
  }

  private static String received(String cpuId, String ticket) {
    return "3;[%s];9800;%s-Received".formatted(cpuId, ticket);
  }

  private static String printed(String cpuId, String ticket) {
    return "4;[%s];9800;%s".formatted(cpuId, ticket);
  }

  private static Map<String, Object> location(String slug) {
    return Map.of(
        "slug", slug,
        "name", "Staging Check",
        "address",
            Map.of(
                "line1", "1 Main St",
                "city", "New York",
                "region", "NY",
                "postalCode", "10001",
                "countryCode", "US"),
        "phone", "+12125550123",
        "timeZone", "America/New_York",
        "currency", "USD",
        "orderPrefix", "SC-");
  }

  private static JsonNode json(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }

  private static String etag(ResponseSpec response) {
    return response.expectBody().returnResult().getResponseHeaders().getETag();
  }

  private static java.util.stream.Stream<JsonNode> stream(JsonNode array) {
    return StreamSupport.stream(array.spliterator(), false);
  }
}
