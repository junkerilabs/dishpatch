package dev.manish.dishpatch.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.application.LiveOrderProperties;
import dev.manish.dishpatch.order.application.OrderChange;
import dev.manish.dishpatch.order.application.OrderStream;
import dev.manish.dishpatch.order.application.OrderStream.Opened;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class OrderStreamWriterTest {

  private static final Instant CHANGED_AT = Instant.parse("2027-03-15T12:00:00.123456Z");

  private final OrderStream stream = mock(OrderStream.class);
  private final OrderChange change =
      new OrderChange(
          UUID.randomUUID(),
          UUID.randomUUID(),
          OrderChange.Type.MISSED,
          Optional.of(OrderStatus.PREPARING),
          Optional.empty(),
          CHANGED_AT);

  @Test
  void write_missedChangesThenReady_thenHeartbeatsUntilTheLongestDuration() throws Exception {
    given(stream.next(any())).willReturn(Optional.empty());

    String events = events(new Opened(stream, List.of(change), true), 50, 400, Optional.empty());

    assertThat(events)
        .containsSubsequence(
            "event:order-changed",
            "id:2027-03-15T12:00:00.123456Z",
            "\"change\":\"MISSED\"",
            "\"status\":\"PREPARING\"",
            "event:ready",
            "event:heartbeat")
        .doesNotContain("event:reload");
    verify(stream, atLeastOnce()).close();
  }

  @Test
  void write_incompleteCatchUp_asksTheClientToReload() throws Exception {
    given(stream.next(any())).willReturn(Optional.empty());

    assertThat(events(new Opened(stream, List.of(), false), 50, 100, Optional.empty()))
        .contains("event:reload")
        .doesNotContain("event:ready");
  }

  @Test
  void write_expiringAccessToken_endsTheStreamWithIt() throws Exception {
    given(stream.next(any())).willReturn(Optional.empty());
    long started = System.nanoTime();

    events(
        new Opened(stream, List.of(), true),
        50,
        Duration.ofMinutes(10).toMillis(),
        Optional.of(Instant.now().plusMillis(300)));

    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(8));
  }

  @Test
  void write_closedStream_endsTheResponse() throws Exception {
    given(stream.next(any())).willReturn(Optional.empty());
    given(stream.isClosed()).willReturn(false, true);

    assertThat(
            events(
                new Opened(stream, List.of(), true),
                Duration.ofSeconds(20).toMillis(),
                Duration.ofMinutes(10).toMillis(),
                Optional.empty()))
        .contains("event:ready")
        .doesNotContain("event:heartbeat");
  }

  /** Reads the whole stream, which ends by itself. */
  private static String events(
      Opened opened, long heartbeatMillis, long longestMillis, Optional<Instant> accessEnds)
      throws Exception {
    LiveOrderProperties settings =
        new LiveOrderProperties(
            Duration.ofMillis(heartbeatMillis),
            Duration.ofMillis(longestMillis),
            Duration.ofMinutes(10),
            1,
            1);
    OrderStreamWriter writer = new OrderStreamWriter(settings, Clock.systemUTC());
    MockMvc mvc =
        MockMvcBuilders.standaloneSetup(new Streaming(writer, opened, accessEnds)).build();
    MvcResult started =
        mvc.perform(get("/stream"))
            .andExpect(header().string("X-Accel-Buffering", "no"))
            .andReturn();
    started.getAsyncResult(10_000);
    return mvc.perform(asyncDispatch(started)).andReturn().getResponse().getContentAsString();
  }

  /** Serves one stream the way the order endpoints do. */
  @RestController
  private record Streaming(OrderStreamWriter writer, Opened opened, Optional<Instant> accessEnds) {

    @GetMapping("/stream")
    SseEmitter stream() {
      return writer.write(opened, accessEnds);
    }
  }
}
