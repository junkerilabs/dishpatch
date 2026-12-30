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
import dev.manish.dishpatch.pricing.OrderChannel;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.CannotCreateTransactionException;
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
          Optional.of(OrderChannel.WEBSITE),
          Optional.empty(),
          CHANGED_AT);

  /** Time passes only while the writer waits for a change, so no test depends on the machine. */
  private final AtomicReference<Instant> now = new AtomicReference<>(CHANGED_AT);

  private final Clock clock = mock(Clock.class);

  @BeforeEach
  void nothingChanges() throws InterruptedException {
    given(clock.instant()).willAnswer(call -> now.get());
    given(stream.next(any()))
        .willAnswer(call -> {
          Duration wait = call.getArgument(0);
          now.updateAndGet(time -> time.plus(wait));
          return Optional.empty();
        });
  }

  @Test
  void write_missedChangesThenReady_thenHeartbeatsUntilTheLongestDuration() throws Exception {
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
    assertThat(events(new Opened(stream, List.of(), false), 50, 100, Optional.empty()))
        .contains("event:reload")
        .doesNotContain("event:ready");
  }

  @Test
  void write_expiringAccessToken_endsTheStreamWithIt() throws Exception {
    events(
        new Opened(stream, List.of(), true),
        Duration.ofSeconds(20).toMillis(),
        Duration.ofMinutes(10).toMillis(),
        Optional.of(CHANGED_AT.plusSeconds(30)));

    assertThat(now.get()).isEqualTo(CHANGED_AT.plusSeconds(30));
  }

  @Test
  void write_closedStream_endsTheResponse() throws Exception {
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

  @Test
  void write_callerNoLongerAllowed_endsTheStreamBeforeTheNextEvent() throws Exception {
    AtomicInteger asked = new AtomicInteger();

    String events =
        events(
            new Opened(stream, List.of(), true),
            Duration.ofSeconds(20).toMillis(),
            Duration.ofMinutes(10).toMillis(),
            Optional.empty(),
            () -> asked.incrementAndGet() == 1);

    assertThat(events).containsOnlyOnce("event:heartbeat");
    assertThat(now.get()).isEqualTo(CHANGED_AT.plusSeconds(40));
    verify(stream, atLeastOnce()).close();
  }

  @Test
  void write_accessThatCannotBeChecked_endsTheStream() throws Exception {
    String events =
        events(
            new Opened(stream, List.of(), true),
            Duration.ofSeconds(20).toMillis(),
            Duration.ofMinutes(10).toMillis(),
            Optional.empty(),
            () -> {
              throw new CannotCreateTransactionException("No connection");
            });

    assertThat(events).contains("event:ready").doesNotContain("event:heartbeat");
  }

  /** Reads the whole stream, which ends by itself. */
  private String events(
      Opened opened, long heartbeatMillis, long longestMillis, Optional<Instant> accessEnds)
      throws Exception {
    return events(opened, heartbeatMillis, longestMillis, accessEnds, () -> true);
  }

  private String events(
      Opened opened,
      long heartbeatMillis,
      long longestMillis,
      Optional<Instant> accessEnds,
      BooleanSupplier stillAllowed)
      throws Exception {
    LiveOrderProperties settings =
        new LiveOrderProperties(
            Duration.ofMillis(heartbeatMillis),
            Duration.ofMillis(longestMillis),
            Duration.ofMinutes(10),
            1,
            1,
            1);
    OrderStreamWriter writer = new OrderStreamWriter(settings, clock);
    MockMvc mvc =
        MockMvcBuilders.standaloneSetup(new Streaming(writer, opened, accessEnds, stillAllowed))
            .build();
    MvcResult started =
        mvc.perform(get("/stream"))
            .andExpect(header().string("X-Accel-Buffering", "no"))
            .andReturn();
    started.getAsyncResult(10_000);
    return mvc.perform(asyncDispatch(started)).andReturn().getResponse().getContentAsString();
  }

  /** Serves one stream the way the order endpoints do. */
  @RestController
  private record Streaming(
      OrderStreamWriter writer,
      Opened opened,
      Optional<Instant> accessEnds,
      BooleanSupplier stillAllowed) {

    @GetMapping("/stream")
    SseEmitter stream() {
      return writer.write(opened, accessEnds, stillAllowed);
    }
  }
}
