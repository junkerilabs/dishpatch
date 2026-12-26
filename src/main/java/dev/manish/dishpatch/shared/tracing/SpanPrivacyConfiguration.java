package dev.manish.dishpatch.shared.tracing;

import io.micrometer.tracing.exporter.SpanFilter;
import io.micrometer.tracing.otel.bridge.OtelFinishedSpan;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.trace.data.DelegatingSpanData;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Keeps personal data and secrets out of the spans that leave the application (KAN-187).
 *
 * <p>Two things the libraries record can hold them. The full address of a request, {@code
 * http.url}, carries guests' order tokens and, in a call to Google, a customer's street and our
 * key; the route template stays, which holds none. The text of an exception can quote a name, an
 * email or an address; its type stays, and its message is in the log, masked, under the same trace
 * id.
 */
@Configuration(proxyBeanMethods = false)
class SpanPrivacyConfiguration {

  private static final AttributeKey<String> FULL_URL = AttributeKey.stringKey("http.url");
  private static final AttributeKey<String> EXCEPTION_TYPE =
      AttributeKey.stringKey("exception.type");

  /**
   * Strips each span before it is exported.
   *
   * @return the filter Spring Boot applies ahead of every exporter
   */
  @Bean
  SpanFilter spanPrivacyFilter() {
    return span ->
        OtelFinishedSpan.fromOtel(new WithoutPersonalData(OtelFinishedSpan.toOtel(span)));
  }

  /** A span without the request's full address and without the text of exceptions. */
  private static final class WithoutPersonalData extends DelegatingSpanData {

    WithoutPersonalData(SpanData span) {
      super(span);
    }

    @Override
    public Attributes getAttributes() {
      return super.getAttributes().toBuilder().remove(FULL_URL).build();
    }

    @Override
    public StatusData getStatus() {
      return StatusData.create(super.getStatus().getStatusCode(), "");
    }

    @Override
    public List<EventData> getEvents() {
      return super.getEvents().stream().map(WithoutPersonalData::withoutText).toList();
    }

    private static EventData withoutText(EventData event) {
      String type = event.getAttributes().get(EXCEPTION_TYPE);
      return EventData.create(
          event.getEpochNanos(),
          event.getName(),
          type == null ? Attributes.empty() : Attributes.of(EXCEPTION_TYPE, type));
    }
  }
}
