package dev.manish.dishpatch.order.api;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.observation.Observation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class LiveStreamMetricsTest {

  @ParameterizedTest
  @CsvSource({
    "/api/v1/locations/1/order-events, false",
    "/api/v1/orders/1/events, false",
    "/api/v1/orders/lookup/token/events, false",
    "/api/v1/orders/1, true",
    "/api/v1/locations/1/orders, true",
  })
  void requests_areTimedUnlessTheyAreLiveStreams(String path, boolean timed) {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", path);

    assertThat(
            new LiveStreamMetrics()
                .liveStreamsAreNotTimed()
                .test(
                    "http.server.requests",
                    new ServerRequestObservationContext(request, new MockHttpServletResponse())))
        .isEqualTo(timed);
  }

  @Test
  void otherObservations_areKept() {
    assertThat(
            new LiveStreamMetrics()
                .liveStreamsAreNotTimed()
                .test("http.client.requests", new Observation.Context()))
        .isTrue();
  }
}
