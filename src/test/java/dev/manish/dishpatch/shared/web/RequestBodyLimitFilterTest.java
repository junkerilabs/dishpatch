package dev.manish.dishpatch.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.error.ProblemResponseWriter;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.util.StreamUtils;
import org.springframework.util.unit.DataSize;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RequestBodyLimitFilterTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final long LIMIT = 16;

  private final RequestBodyLimitFilter filter =
      new RequestBodyLimitFilter(
          new RequestBodyProperties(
              DataSize.ofBytes(LIMIT),
              List.of(new RequestBodyProperties.Route("/webhooks/**", DataSize.ofBytes(64)))),
          new ProblemResponseWriter(JSON));

  private final MockHttpServletResponse response = new MockHttpServletResponse();
  private final AtomicReference<ServletRequest> passedOn = new AtomicReference<>();

  @Test
  void declaredLengthOverLimit_isRefusedWithProblemBeforeTheChain() throws Exception {
    MockHttpServletRequest request = post("/api/v1/orders", bytes(LIMIT + 1));

    run(request);

    assertThat(passedOn.get()).isNull();
    assertThat(response.getStatus()).isEqualTo(413);
    assertThat(response.getContentType()).isEqualTo("application/problem+json");
    JsonNode problem = JSON.readTree(response.getContentAsString());
    assertThat(problem.path("code").asString()).isEqualTo("PAYLOAD_TOO_LARGE");
    assertThat(problem.path("detail").asString())
        .isEqualTo("The request body is larger than the 16-byte limit for this endpoint.");
  }

  @Test
  void bodyAtTheLimit_isPassedOnWhole() throws Exception {
    byte[] body = bytes(LIMIT);

    run(post("/api/v1/orders", body));

    assertThat(StreamUtils.copyToByteArray(passedOn.get().getInputStream())).isEqualTo(body);
  }

  @Test
  void undeclaredLengthOverLimit_failsWhileReading() throws Exception {
    run(undeclared("/api/v1/orders", bytes(LIMIT + 1)));

    ServletInputStream stream = passedOn.get().getInputStream();
    assertThatThrownBy(() -> StreamUtils.copyToByteArray(stream))
        .isInstanceOf(RequestBodyTooLargeException.class)
        .hasMessageContaining("16-byte limit")
        .satisfies(thrown ->
            assertThat(((RequestBodyTooLargeException) thrown).limitBytes()).isEqualTo(LIMIT));
  }

  @Test
  void readingByteByByte_failsOnTheFirstByteOverTheLimit() throws Exception {
    run(undeclared("/api/v1/orders", bytes(LIMIT + 1)));

    ServletInputStream stream = passedOn.get().getInputStream();
    for (int i = 0; i < LIMIT; i++) {
      assertThat(stream.read()).isNotNegative();
    }
    assertThatThrownBy(stream::read).isInstanceOf(RequestBodyTooLargeException.class);
  }

  @Test
  void readingPastTheEnd_reportsEndOfStream() throws Exception {
    run(undeclared("/api/v1/orders", bytes(1)));

    ServletInputStream stream = passedOn.get().getInputStream();
    assertThat(stream.read()).isNotNegative();
    assertThat(stream.read()).isEqualTo(-1);
    assertThat(stream.read(new byte[4], 0, 4)).isEqualTo(-1);
    assertThat(stream.isFinished()).isTrue();
    assertThat(stream.isReady()).isTrue();
    stream.close();
  }

  @Test
  void listedRoute_getsItsOwnLimit() throws Exception {
    byte[] body = bytes(64);

    run(post("/webhooks/payments", body));

    assertThat(StreamUtils.copyToByteArray(passedOn.get().getInputStream())).isEqualTo(body);
  }

  @Test
  void listedRoute_isMatchedWithinTheContextPath() throws Exception {
    MockHttpServletRequest request = post("/app/webhooks/payments", bytes(65));
    request.setContextPath("/app");

    run(request);

    assertThat(response.getStatus()).isEqualTo(413);
    assertThat(JSON.readTree(response.getContentAsString()).path("detail").asString())
        .contains("64-byte limit");
  }

  @Test
  void reader_isLimitedAndUsesTheRequestEncoding() throws Exception {
    MockHttpServletRequest request =
        post("/api/v1/orders", "café".getBytes(StandardCharsets.UTF_8));
    request.setCharacterEncoding(StandardCharsets.UTF_8);

    run(request);

    BufferedReader reader = passedOn.get().getReader();
    assertThat(reader.readLine()).isEqualTo("café");
    assertThat(passedOn.get().getReader()).isSameAs(reader);
  }

  @Test
  void reader_withoutEncoding_readsUtf8() throws Exception {
    MockHttpServletRequest request = post("/api/v1/orders", "é".getBytes(StandardCharsets.UTF_8));

    run(request);

    assertThat(passedOn.get().getReader().readLine()).isEqualTo("é");
  }

  @Test
  void streamAndReader_cannotBothBeUsed() throws Exception {
    run(post("/api/v1/orders", bytes(2)));
    HttpServletRequest first = (HttpServletRequest) passedOn.get();
    assertThat(first.getInputStream()).isSameAs(first.getInputStream());
    assertThatThrownBy(first::getReader).isInstanceOf(IllegalStateException.class);

    run(post("/api/v1/orders", bytes(2)));
    HttpServletRequest second = (HttpServletRequest) passedOn.get();
    second.getReader();
    assertThatThrownBy(second::getInputStream).isInstanceOf(IllegalStateException.class);
  }

  private void run(MockHttpServletRequest request) throws ServletException, IOException {
    passedOn.set(null);
    MockFilterChain chain =
        new MockFilterChain() {
          @Override
          public void doFilter(ServletRequest servletRequest, jakarta.servlet.ServletResponse r) {
            passedOn.set(servletRequest);
          }
        };
    filter.doFilter(request, response, chain);
  }

  private static MockHttpServletRequest post(String uri, byte[] body) {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", uri);
    request.setContent(body);
    return request;
  }

  /** A request that declares no length, as a chunked upload does. */
  private static MockHttpServletRequest undeclared(String uri, byte[] body) {
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", uri) {
          @Override
          public long getContentLengthLong() {
            return -1;
          }
        };
    request.setContent(body);
    return request;
  }

  private static byte[] bytes(long count) {
    byte[] body = new byte[(int) count];
    java.util.Arrays.fill(body, (byte) 'a');
    return body;
  }
}
