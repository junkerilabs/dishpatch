package dev.manish.dishpatch.load;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.asLongAs;
import static io.gatling.javaapi.core.CoreDsl.constantUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.doIf;
import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.core.CoreDsl.percent;
import static io.gatling.javaapi.core.CoreDsl.rampUsers;
import static io.gatling.javaapi.core.CoreDsl.rampUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.randomSwitch;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.http.HttpDsl.header;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.ChainBuilder;
import io.gatling.javaapi.core.OpenInjectionStep;
import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Simulation;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The workload model's busiest hour (KAN-166), or a multiple of it with {@code -DloadFactor}, run
 * against the budgets in budgets.properties:
 *
 * <ul>
 *   <li>customers browsing locations and their public menus;
 *   <li>guests ordering: menu, cart check and a cash pickup order;
 *   <li>loyalty members ordering: sign-in, their points and rewards, then the same order;
 *   <li>staff screens reloading their data and the location's order list, and accepting new orders.
 * </ul>
 *
 * <p>Live order updates over server-sent events are deferred (KAN-107), so kitchen screens follow
 * new orders by reloading the order list, which this simulation does.
 * docs/operations/performance.md explains the mix.
 */
public final class PeakTrafficSimulation extends Simulation {

  /** Session flag for the one screen per location that accepts waiting orders. */
  private static final String COUNTER_SCREEN_KEY = "counterScreen";

  /** Requests in one browsing session: list, view, menu, and reviews half the time. */
  private static final double REQUESTS_PER_BROWSING_SESSION = 3.5;

  /** Requests in one guest order: list, menu, CSRF cookie, cart check, order. */
  private static final double REQUESTS_PER_GUEST_ORDER = 5;

  /**
   * Requests in one member order: list, CSRF cookie, sign-in, points, rewards, menu, cart check,
   * order, and points history half the time.
   */
  private static final double REQUESTS_PER_MEMBER_ORDER = 8.5;

  /**
   * Requests in one staff screen reload that always happen: profile, categories, printers and the
   * order list. Accepting a new order adds two more when one is waiting.
   */
  private static final int REQUESTS_PER_RELOAD = 4;

  private final Workload workload = Workload.fromSystemProperties();
  private volatile Instant endOfRun = Instant.MAX;

  /** Screens started so far, to hand out locations in turn. */
  private final AtomicInteger screensStarted = new AtomicInteger();

  /** Sets up the four user groups and the budgets. */
  public PeakTrafficSimulation() {
    double sessionsPerSecond = workload.browsingSessionsPerSecond();
    double memberOrdersPerSecond = workload.ordersPerSecond() * workload.memberOrderShare();
    double guestOrdersPerSecond = workload.ordersPerSecond() - memberOrdersPerSecond;
    int screens = workload.openScreens();

    setUp(
            browsing().injectOpen(arrivals(sessionsPerSecond)),
            guestOrdering().injectOpen(arrivals(guestOrdersPerSecond)),
            memberOrdering().injectOpen(arrivals(memberOrdersPerSecond)),
            staffScreens().injectOpen(rampUsers(screens).during(workload.rampUp())))
        .protocols(Requests.protocol(workload))
        .slos(
            Budgets.slos(
                expectedRequestsPerSecond(
                    sessionsPerSecond, guestOrdersPerSecond, memberOrdersPerSecond, screens)));
  }

  @Override
  public void before() {
    endOfRun = Instant.now().plus(workload.total());
  }

  /** New users arriving at a rate: ramped up to it, then held. */
  private OpenInjectionStep[] arrivals(double perSecond) {
    return new OpenInjectionStep[] {
      rampUsersPerSec(0).to(perSecond).during(workload.rampUp()),
      constantUsersPerSec(perSecond).during(workload.steadyState())
    };
  }

  /** Opens the location list as a visitor and picks one location. */
  private static ChainBuilder pickLocation() {
    return exec(
        http("list locations")
            .get("/api/v1/locations?size=20")
            .check(
                status().is(200), jsonPath("$.content[*].id").findRandom().saveAs("locationId")));
  }

  /**
   * A customer opens the location list, picks one location, reads its menu and sometimes its
   * reviews, and leaves without ordering.
   */
  private static ScenarioBuilder browsing() {
    return scenario("Customers browsing")
        .exec(pickLocation())
        .pause(Duration.ofSeconds(2), Duration.ofSeconds(5))
        .exec(http("view location").get("/api/v1/locations/#{locationId}").check(status().is(200)))
        .exec(Requests.viewMenu())
        .pause(Duration.ofSeconds(3), Duration.ofSeconds(10))
        .exec(
            randomSwitch()
                .on(
                    percent(50.0)
                        .then(
                            http("list reviews")
                                .get("/api/v1/locations/#{locationId}/reviews")
                                .check(status().is(200)))));
  }

  /**
   * A guest picks a location, builds a cart from its menu and places a cash pickup order, with the
   * CSRF cookie the storefront fetches first.
   */
  private static ScenarioBuilder guestOrdering() {
    return scenario("Guests ordering")
        .exec(pickLocation())
        .exec(Requests.viewMenu())
        .exec(Requests.csrfCookie())
        .pause(Duration.ofSeconds(20), Duration.ofSeconds(60))
        .exec(Requests.checkOutAndPlaceOrder(true));
  }

  /**
   * A loyalty member signs in, looks at their points and rewards, orders the same way as a guest
   * and sometimes reads their points history afterwards.
   */
  private ScenarioBuilder memberOrdering() {
    String bearer = Requests.BEARER;
    return scenario("Loyalty members ordering")
        .exec(pickLocation())
        .exec(Requests.signInAsCustomer(workload))
        .exec(
            http("my loyalty")
                .get("/api/v1/loyalty/me")
                .header("Authorization", bearer)
                .check(status().is(200)),
            http("my rewards")
                .get("/api/v1/loyalty/me/rewards")
                .header("Authorization", bearer)
                .check(status().is(200)))
        .exec(Requests.viewMenu())
        .pause(Duration.ofSeconds(20), Duration.ofSeconds(60))
        .exec(Requests.checkOutAndPlaceOrder(false))
        .exec(
            randomSwitch()
                .on(
                    percent(50.0)
                        .then(
                            http("my points history")
                                .get("/api/v1/loyalty/me/transactions")
                                .header("Authorization", bearer)
                                .check(status().is(200)))));
  }

  /**
   * A staff screen signs in once at the start of service, takes the next location in turn, then
   * reloads its data and the location's order list at the workload's refresh interval until the run
   * ends. The first screen at each location is the counter screen: when an order is waiting it
   * accepts it, so every location that does not accept orders by itself has exactly one screen
   * accepting, and anything but 200 is a failure rather than a race between screens.
   */
  private ScenarioBuilder staffScreens() {
    String bearer = Requests.BEARER;
    ChainBuilder acceptWaitingOrder =
        doIf(session ->
                session.getBoolean(COUNTER_SCREEN_KEY) && session.contains("pendingOrderId"))
            .then(
                exec(
                    http("read order")
                        .get("/api/v1/orders/#{pendingOrderId}")
                        .header("Authorization", bearer)
                        .check(status().is(200), header("ETag").saveAs("orderEtag")),
                    http("accept order")
                        .patch("/api/v1/orders/#{pendingOrderId}/status")
                        .header("Authorization", bearer)
                        .header("If-Match", "#{orderEtag}")
                        .body(StringBody("{\"status\": \"CONFIRMED\"}"))
                        .check(status().is(200))));
    ChainBuilder reload =
        exec(session -> session.remove("pendingOrderId"))
            .exec(
                http("my profile")
                    .get("/api/v1/me")
                    .header("Authorization", bearer)
                    .check(status().is(200)),
                http("list menu categories")
                    .get("/api/v1/menu/categories?locationId=#{locationId}")
                    .header("Authorization", bearer)
                    .check(status().is(200)),
                http("list printers")
                    .get("/api/v1/locations/#{locationId}/printers")
                    .header("Authorization", bearer)
                    .check(status().is(200)),
                http("list orders")
                    .get("/api/v1/orders?locationId=#{locationId}&size=20")
                    .header("Authorization", bearer)
                    .check(
                        status().is(200),
                        jsonPath("$.orders[?(@.status == 'PENDING')].id")
                            .findRandom()
                            .optional()
                            .saveAs("pendingOrderId")))
            .exec(acceptWaitingOrder);

    return scenario("Staff screens")
        .exec(Requests.signIn(workload))
        .exec(
            http("pick location")
                .get("/api/v1/locations?size=%d".formatted(workload.locations()))
                .check(status().is(200), jsonPath("$.content[*].id").findAll().saveAs("locations")))
        .exec(session -> {
          List<String> locations = session.getList("locations");
          int screen = screensStarted.getAndIncrement();
          return session
              .set("locationId", locations.get(screen % locations.size()))
              .set(COUNTER_SCREEN_KEY, screen < locations.size());
        })
        .exec(
            asLongAs(session -> Instant.now().isBefore(endOfRun))
                .on(exec(reload).pace(workload.screenRefresh())));
  }

  /**
   * The least mean request rate over the run when the server keeps up, ramp-up included. Accepting
   * orders only adds to it, so it is left out.
   */
  private double expectedRequestsPerSecond(
      double sessionsPerSecond,
      double guestOrdersPerSecond,
      double memberOrdersPerSecond,
      int screens) {
    double atFullLoad =
        sessionsPerSecond * REQUESTS_PER_BROWSING_SESSION
            + guestOrdersPerSecond * REQUESTS_PER_GUEST_ORDER
            + memberOrdersPerSecond * REQUESTS_PER_MEMBER_ORDER
            + screens * REQUESTS_PER_RELOAD / (double) workload.screenRefresh().toSeconds();
    double rampSeconds = workload.rampUp().toSeconds();
    double totalSeconds = workload.total().toSeconds();
    return atFullLoad * (totalSeconds - rampSeconds / 2) / totalSeconds;
  }
}
