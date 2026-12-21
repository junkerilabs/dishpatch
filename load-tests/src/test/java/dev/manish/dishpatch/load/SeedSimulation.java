package dev.manish.dishpatch.load;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.atOnceUsers;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.core.CoreDsl.repeat;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.core.CoreDsl.slo;
import static io.gatling.javaapi.http.HttpDsl.header;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Simulation;

/**
 * Creates the data the load test reads, through the public API as the owner: the workload's
 * locations, each open around the clock with a few menu categories. run.sh has already created the
 * tenant and the owner, which the API has no endpoint for. Every request must succeed, or the run
 * stops before any load is applied.
 */
public final class SeedSimulation extends Simulation {

  private static final int CATEGORIES_PER_LOCATION = 6;

  private static final String ALL_DAY_EVERY_DAY =
      """
      {"windows": [
        {"day": "MONDAY", "opensAt": "00:00:00", "closesAt": "23:59:00"},
        {"day": "TUESDAY", "opensAt": "00:00:00", "closesAt": "23:59:00"},
        {"day": "WEDNESDAY", "opensAt": "00:00:00", "closesAt": "23:59:00"},
        {"day": "THURSDAY", "opensAt": "00:00:00", "closesAt": "23:59:00"},
        {"day": "FRIDAY", "opensAt": "00:00:00", "closesAt": "23:59:00"},
        {"day": "SATURDAY", "opensAt": "00:00:00", "closesAt": "23:59:00"},
        {"day": "SUNDAY", "opensAt": "00:00:00", "closesAt": "23:59:00"}
      ]}\
      """;

  /** Sets up the single seeding user. */
  public SeedSimulation() {
    Workload workload = Workload.fromSystemProperties();
    String bearer = "Bearer #{%s}".formatted(Requests.ACCESS_TOKEN_KEY);

    ScenarioBuilder seed =
        scenario("Seed locations and menus")
            .exec(Requests.signIn(workload))
            .exec(
                repeat(workload.locations(), "n")
                    .on(
                        http("create location")
                            .post("/api/v1/admin/locations")
                            .header("Authorization", bearer)
                            .body(
                                StringBody(
                                    """
                                    {"name": "Load test kitchen #{n}", "slug": "load-#{n}",
                                     "orderPrefix": "L#{n}-", "phone": "+12125550123",
                                     "currency": "USD", "timeZone": "America/New_York",
                                     "address": {"line1": "#{n} Main Street", "city": "New York",
                                                 "region": "NY", "postalCode": "10001",
                                                 "countryCode": "US"}}\
                                    """))
                            .check(
                                status().is(201),
                                jsonPath("$.id").saveAs("locationId"),
                                header("ETag").saveAs("etag")),
                        http("set opening hours")
                            .put("/api/v1/admin/locations/#{locationId}/hours")
                            .header("Authorization", bearer)
                            .header("If-Match", "#{etag}")
                            .body(StringBody(ALL_DAY_EVERY_DAY))
                            .check(status().is(200)),
                        repeat(CATEGORIES_PER_LOCATION, "c")
                            .on(
                                http("create menu category")
                                    .post("/api/v1/menu/categories")
                                    .header("Authorization", bearer)
                                    .body(
                                        StringBody(
                                            """
                                            {"name": "Category #{c}", "locationId": "#{locationId}"}\
                                            """))
                                    .check(status().is(201)))));

    setUp(seed.injectOpen(atOnceUsers(1)))
        .protocols(Requests.protocol(workload))
        .slos(slo.requests().errorCount().is(0));
  }
}
