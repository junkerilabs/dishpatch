package dev.manish.dishpatch.order.api;

import io.micrometer.observation.ObservationPredicate;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Keeps live streams out of the request timings (KAN-107). A stream lasts minutes by design, so
 * timing it as a request would read as a slow API and set off the latency alert. The open streams
 * are counted instead ({@code dishpatch.orders.live.streams}).
 */
@Configuration(proxyBeanMethods = false)
public class LiveStreamMetrics {

  private static final RequestMatcher STREAMS =
      new OrRequestMatcher(
          List.of(
              path("/api/v1/locations/*/order-events"),
              path("/api/v1/orders/*/events"),
              path("/api/v1/orders/lookup/*/events")));

  /**
   * Tells which requests are observed.
   *
   * @return the rule: every request but a live stream
   */
  @Bean
  ObservationPredicate liveStreamsAreNotTimed() {
    return (name, context) ->
        !(context instanceof ServerRequestObservationContext request
            && STREAMS.matches(request.getCarrier()));
  }

  private static RequestMatcher path(String pattern) {
    return PathPatternRequestMatcher.withDefaults().matcher(pattern);
  }
}
