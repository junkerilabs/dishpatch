package dev.manish.dishpatch.shared.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.logging.LogFields;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Scope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class TaskOriginTest {

  private static final String TRACE = "0af7651916cd43dd8448eb211c80319c";
  private static final String SPAN = "b7ad6b7169203331";
  private static final String TRACEPARENT = "00-%s-%s-01".formatted(TRACE, SPAN);

  @AfterEach
  void clear() {
    MDC.clear();
  }

  @Test
  @SuppressWarnings("try")
  void requestInsideTrace_storesBoth_andReadsThemBack() {
    MDC.put(LogFields.REQUEST_ID, "req-1");
    SpanContext span =
        SpanContext.create(TRACE, SPAN, TraceFlags.getSampled(), TraceState.getDefault());

    String stored;
    try (Scope scope = Span.wrap(span).makeCurrent()) {
      stored = RequestIdTaskData.currentRequestId();
    }

    assertThat(stored).isEqualTo("req-1;" + TRACEPARENT);
    assertThat(TaskOrigin.of(new Data(stored))).isEqualTo(new TaskOrigin("req-1", TRACEPARENT));
  }

  @Test
  void outsideTrace_onlyTheRequestIdIsStored() {
    MDC.put(LogFields.REQUEST_ID, "req-1");

    assertThat(RequestIdTaskData.currentRequestId()).isEqualTo("req-1");
  }

  @Test
  void outsideRequest_nothingIsStored() {
    assertThat(RequestIdTaskData.currentRequestId()).isEqualTo(RequestIdTaskData.NO_REQUEST);
  }

  @Test
  void taskStoredBeforeTracing_stillHasItsRequest() {
    assertThat(TaskOrigin.of(new Data("req-1"))).isEqualTo(new TaskOrigin("req-1", ""));
  }

  @Test
  void dataWithoutRequest_hasNoOrigin() {
    TaskOrigin none = new TaskOrigin("", "");

    assertThat(TaskOrigin.of(new Data(null))).isEqualTo(none);
    assertThat(TaskOrigin.of("other data")).isEqualTo(none);
    assertThat(TaskOrigin.of(null)).isEqualTo(none);
  }

  private record Data(String requestId) implements RequestIdTaskData {}
}
