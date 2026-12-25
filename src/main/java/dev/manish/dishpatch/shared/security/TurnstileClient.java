package dev.manish.dishpatch.shared.security;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.PostExchange;

/**
 * Cloudflare Turnstile's siteverify call, as a Spring HTTP service client. The base URL and the
 * connect and read timeouts come from {@code spring.http.serviceclient.turnstile.*}.
 */
interface TurnstileClient {

  /**
   * Asks Cloudflare whether a widget token is valid. A token works once and for 300 seconds.
   *
   * @param request the secret key, the token and the client address
   * @return Cloudflare's verdict
   */
  @PostExchange("/turnstile/v0/siteverify")
  Verdict siteverify(@RequestBody Siteverify request);

  /**
   * The siteverify request.
   *
   * @param secret the site's secret key
   * @param response the token the widget gave the browser
   * @param remoteip the client address, which Cloudflare checks against the one that solved it
   */
  record Siteverify(String secret, String response, String remoteip) {

    /** Keeps the secret out of logs. */
    @Override
    public String toString() {
      return "Siteverify[remoteip=%s]".formatted(remoteip);
    }
  }

  /**
   * The parts of Cloudflare's answer the check uses. Cloudflare sends more, such as {@code
   * challenge_ts}, and may add to it; the application's own JSON rule would refuse those.
   *
   * @param success whether the token is valid
   * @param errorCodes why it is not, such as {@code timeout-or-duplicate}
   * @param hostname the site the widget ran on
   * @param action the action the widget was given; empty when it was given none
   */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Verdict(
      boolean success,
      @JsonProperty("error-codes") List<String> errorCodes,
      String hostname,
      String action) {

    /** Treats a missing list as empty. */
    public Verdict {
      errorCodes = errorCodes == null ? List.of() : List.copyOf(errorCodes);
    }
  }
}
