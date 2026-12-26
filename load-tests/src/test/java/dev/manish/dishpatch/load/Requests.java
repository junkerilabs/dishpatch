package dev.manish.dishpatch.load;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.http.HttpDsl.CookieKey;
import static io.gatling.javaapi.http.HttpDsl.getCookieValue;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.ChainBuilder;
import io.gatling.javaapi.http.HttpProtocolBuilder;
import io.gatling.javaapi.http.HttpRequestActionBuilder;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** The HTTP setup and request chains the simulations share. */
final class Requests {

  /** Gatling session key holding the access token. */
  static final String ACCESS_TOKEN_KEY = "accessToken";

  /** The Authorization header value for the signed-in session. */
  static final String BEARER = "Bearer #{%s}".formatted(ACCESS_TOKEN_KEY);

  private static final String EMAIL_KEY = "signInEmail";
  private static final String PASSWORD_KEY = "signInPassword";

  private Requests() {}

  /** Every request names the seeded tenant and accepts JSON, as the web app does. */
  static HttpProtocolBuilder protocol(Workload workload) {
    return http.baseUrl(workload.baseUrl())
        .acceptHeader("application/json")
        .contentTypeHeader("application/json")
        .header("X-Tenant", workload.tenant())
        .userAgentHeader("dishpatch-load-test");
  }

  /** Signs in as the seeded owner. */
  static ChainBuilder signIn(Workload workload) {
    return exec(session ->
            session
                .set(EMAIL_KEY, workload.ownerEmail())
                .set(PASSWORD_KEY, workload.ownerPassword()))
        .exec(signIn());
  }

  /** Signs in as one of the seeded customers, picked at random. */
  static ChainBuilder signInAsCustomer(Workload workload) {
    return exec(session ->
            session
                .set(
                    EMAIL_KEY,
                    customerEmail(ThreadLocalRandom.current().nextInt(workload.customers())))
                .set(PASSWORD_KEY, workload.customerPassword()))
        .exec(signIn());
  }

  /**
   * Signs in as the seeded customer whose index is in the session.
   *
   * @param indexKey the session key holding the index, from 0
   */
  static ChainBuilder signInAsCustomer(Workload workload, String indexKey) {
    return exec(session ->
            session
                .set(EMAIL_KEY, customerEmail(session.getInt(indexKey)))
                .set(PASSWORD_KEY, workload.customerPassword()))
        .exec(signIn());
  }

  /**
   * The email of a seeded customer, as seed-tenant.sql names them.
   *
   * @param index from 0 to one less than the number of customers
   */
  static String customerEmail(int index) {
    return "customer-%d@load-test.invalid".formatted(index + 1);
  }

  /**
   * Opens a location's public menu, as the storefront does, and keeps one available item for an
   * order.
   */
  static ChainBuilder viewMenu() {
    return exec(
        http("view menu")
            .get("/api/v1/locations/#{locationId}/menu")
            .check(
                status().is(200),
                jsonPath("$.categories[*].items[?(@.available == true)].id")
                    .findRandom()
                    .saveAs("itemId")));
  }

  /**
   * Checks the cart and places a pickup order paid in cash at the counter, so no card payment
   * leaves the test. The web app sends a new idempotency key for each order, and the CSRF token
   * from {@link #csrfCookie()} or the sign-in.
   *
   * @param guest whether the order is a guest's, with their details; otherwise the session is a
   *     signed-in customer
   */
  static ChainBuilder checkOutAndPlaceOrder(boolean guest) {
    String guestDetails =
        guest
            ? """
            "guest": {"name": "Load test guest", "email": "guest-#{orderKey}@load-test.invalid",
                      "phone": "+12125550123"},
            """
            : "";
    HttpRequestActionBuilder cartCheck =
        http("check cart")
            .post("/api/v1/locations/#{locationId}/cart-check")
            .header("X-XSRF-TOKEN", "#{xsrf}")
            .body(
                StringBody(
                    """
                    {"fulfillment": "PICKUP", "lines": [{"itemId": "#{itemId}", "quantity": 2}]}\
                    """))
            .check(status().is(200));
    HttpRequestActionBuilder placeOrder =
        http("place order")
            .post("/api/v1/locations/#{locationId}/orders")
            .header("Idempotency-Key", "#{orderKey}")
            .header("X-XSRF-TOKEN", "#{xsrf}")
            .body(
                StringBody(
                    """
                    {%s"fulfillment": "PICKUP", "paymentMethod": "CASH_ON_PICKUP",
                     "lines": [{"itemId": "#{itemId}", "quantity": 2}]}\
                    """
                        .formatted(guestDetails)))
            .check(status().is(201));
    if (!guest) {
      cartCheck = cartCheck.header("Authorization", BEARER);
      placeOrder = placeOrder.header("Authorization", BEARER);
    }
    return exec(session -> session.set("orderKey", UUID.randomUUID().toString()))
        .exec(cartCheck)
        .exec(placeOrder);
  }

  /**
   * Fetches the CSRF cookie, as the web app does before its first change, and keeps its value for
   * the {@code X-XSRF-TOKEN} header.
   */
  static ChainBuilder csrfCookie() {
    return exec(http("csrf cookie").get("/api/v1/auth/csrf").check(status().is(204)))
        .exec(getCookieValue(CookieKey("__Host-XSRF-TOKEN").saveAs("xsrf")));
  }

  /**
   * Signs in the way the web app does: fetch the CSRF cookie, then send it back in the {@code
   * X-XSRF-TOKEN} header with the credentials. Saves the access token as {@link #ACCESS_TOKEN_KEY}.
   */
  private static ChainBuilder signIn() {
    return exec(csrfCookie())
        .exec(
            http("sign in")
                .post("/api/v1/auth/login")
                .header("X-XSRF-TOKEN", "#{xsrf}")
                .body(
                    StringBody(
                        """
                        {"email": "#{%s}", "password": "#{%s}"}\
                        """
                            .formatted(EMAIL_KEY, PASSWORD_KEY)))
                .check(status().is(200), jsonPath("$.accessToken").saveAs(ACCESS_TOKEN_KEY)));
  }
}
