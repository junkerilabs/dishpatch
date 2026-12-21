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

/** The HTTP setup and request chains the simulations share. */
final class Requests {

  /** Gatling session key holding the access token. */
  static final String ACCESS_TOKEN_KEY = "accessToken";

  private Requests() {}

  /** Every request names the seeded tenant and accepts JSON, as the web app does. */
  static HttpProtocolBuilder protocol(Workload workload) {
    return http.baseUrl(workload.baseUrl())
        .acceptHeader("application/json")
        .contentTypeHeader("application/json")
        .header("X-Tenant", workload.tenant())
        .userAgentHeader("dishpatch-load-test");
  }

  /**
   * Signs in as the seeded owner the way the web app does: fetch the CSRF cookie, then send it back
   * in the {@code X-XSRF-TOKEN} header with the credentials. Saves the access token as {@link
   * #ACCESS_TOKEN_KEY}.
   */
  static ChainBuilder signIn(Workload workload) {
    return exec(session ->
            session
                .set("ownerEmail", workload.ownerEmail())
                .set("ownerPassword", workload.ownerPassword()))
        .exec(http("csrf cookie").get("/api/v1/auth/csrf").check(status().is(204)))
        .exec(getCookieValue(CookieKey("XSRF-TOKEN").saveAs("xsrf")))
        .exec(
            http("sign in")
                .post("/api/v1/auth/login")
                .header("X-XSRF-TOKEN", "#{xsrf}")
                .body(
                    StringBody(
                        """
                        {"email": "#{ownerEmail}", "password": "#{ownerPassword}"}\
                        """))
                .check(status().is(200), jsonPath("$.accessToken").saveAs(ACCESS_TOKEN_KEY)));
  }
}
