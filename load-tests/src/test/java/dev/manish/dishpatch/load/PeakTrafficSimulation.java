package dev.manish.dishpatch.load;

import static io.gatling.javaapi.core.CoreDsl.asLongAs;
import static io.gatling.javaapi.core.CoreDsl.constantUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.core.CoreDsl.percent;
import static io.gatling.javaapi.core.CoreDsl.rampUsers;
import static io.gatling.javaapi.core.CoreDsl.rampUsersPerSec;
import static io.gatling.javaapi.core.CoreDsl.randomSwitch;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.ChainBuilder;
import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Simulation;
import java.time.Duration;
import java.time.Instant;

/**
 * The workload model's busiest hour (KAN-166), or a multiple of it with {@code -DloadFactor}:
 * customers browsing locations and staff screens reloading their data, run against the budgets in
 * budgets.properties.
 *
 * <p>Order placement, the order list and live order updates join this simulation when their
 * endpoints are built (KAN-97 and the live updates story); docs/operations/performance.md lists
 * what each will add.
 */
public final class PeakTrafficSimulation extends Simulation {

  /** Requests in one browsing session: list, view, and reviews half the time. */
  private static final double REQUESTS_PER_SESSION = 2.5;

  /** Requests in one staff screen reload. */
  private static final int REQUESTS_PER_RELOAD = 3;

  private final Workload workload = Workload.fromSystemProperties();
  private volatile Instant endOfRun = Instant.MAX;

  /** Sets up both user groups and the budgets. */
  public PeakTrafficSimulation() {
    double sessionsPerSecond = workload.browsingSessionsPerSecond();
    int screens = workload.openScreens();

    setUp(
            browsing()
                .injectOpen(
                    rampUsersPerSec(0).to(sessionsPerSecond).during(workload.rampUp()),
                    constantUsersPerSec(sessionsPerSecond).during(workload.steadyState())),
            staffScreens().injectOpen(rampUsers(screens).during(workload.rampUp())))
        .protocols(Requests.protocol(workload))
        .slos(Budgets.slos(expectedRequestsPerSecond(sessionsPerSecond, screens)));
  }

  @Override
  public void before() {
    endOfRun = Instant.now().plus(workload.total());
  }

  /** A customer opens the location list, picks one location and sometimes reads its reviews. */
  private static ScenarioBuilder browsing() {
    return scenario("Customers browsing")
        .exec(
            http("list locations")
                .get("/api/v1/locations?size=20")
                .check(
                    status().is(200),
                    jsonPath("$.content[*].id").findRandom().saveAs("locationId")))
        .pause(Duration.ofSeconds(2), Duration.ofSeconds(5))
        .exec(http("view location").get("/api/v1/locations/#{locationId}").check(status().is(200)))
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
   * A staff screen signs in once at the start of service, picks its location, then reloads its data
   * at the workload's refresh interval until the run ends.
   */
  private ScenarioBuilder staffScreens() {
    String bearer = "Bearer #{%s}".formatted(Requests.ACCESS_TOKEN_KEY);
    ChainBuilder reload =
        exec(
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
                .check(status().is(200)));

    return scenario("Staff screens")
        .exec(Requests.signIn(workload))
        .exec(
            http("pick location")
                .get("/api/v1/locations?size=%d".formatted(workload.locations()))
                .check(
                    status().is(200),
                    jsonPath("$.content[*].id").findRandom().saveAs("locationId")))
        .exec(
            asLongAs(session -> Instant.now().isBefore(endOfRun))
                .on(exec(reload).pace(workload.screenRefresh())));
  }

  /** The mean request rate over the run when the server keeps up, ramp-up included. */
  private double expectedRequestsPerSecond(double sessionsPerSecond, int screens) {
    double atFullLoad =
        sessionsPerSecond * REQUESTS_PER_SESSION
            + screens * REQUESTS_PER_RELOAD / (double) workload.screenRefresh().toSeconds();
    double rampSeconds = workload.rampUp().toSeconds();
    double totalSeconds = workload.total().toSeconds();
    return atFullLoad * (totalSeconds - rampSeconds / 2) / totalSeconds;
  }
}
