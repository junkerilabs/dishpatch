package dev.manish.dishpatch.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.manish.dishpatch.shared.logging.LogFields;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.event.KeyValuePair;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

class RequestIdFilterTest {

  private final RequestIdFilter filter = new RequestIdFilter();
  private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
  private final Logger logger = (Logger) LoggerFactory.getLogger(RequestIdFilter.class);

  @BeforeEach
  void attachAppender() {
    appender.start();
    logger.addAppender(appender);
  }

  @AfterEach
  void detachAppender() {
    logger.detachAppender(appender);
    MDC.clear();
  }

  @Test
  void validHeader_isUsedInMdcAttributeAndResponse() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders/1");
    request.addHeader(RequestIdFilter.HEADER, "client-id-123");
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicReference<String> duringRequest = new AtomicReference<>();

    filter.doFilter(
        request, response, (req, res) -> duringRequest.set(MDC.get(LogFields.REQUEST_ID)));

    assertThat(duringRequest.get()).isEqualTo("client-id-123");
    assertThat(request.getAttribute(RequestIdFilter.ATTRIBUTE)).isEqualTo("client-id-123");
    assertThat(response.getHeader(RequestIdFilter.HEADER)).isEqualTo("client-id-123");
  }

  @Test
  void missingHeader_generatesUuid() throws Exception {
    MockHttpServletResponse response = run(new MockHttpServletRequest("GET", "/"));

    assertThat(UUID.fromString(response.getHeader(RequestIdFilter.HEADER))).isNotNull();
  }

  @ParameterizedTest
  @ValueSource(strings = {"abc", "0193b7a2-1c4e-7b1a-9f00-000000000001", "trace.id_01"})
  void allowedHeaderForms_areKept(String id) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
    request.addHeader(RequestIdFilter.HEADER, id);

    assertThat(run(request).getHeader(RequestIdFilter.HEADER)).isEqualTo(id);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "has space", "forged\nlog line", "quote\"", "café"})
  void otherHeaderForms_areReplacedWithUuidNotEchoed(String id) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
    request.addHeader(RequestIdFilter.HEADER, id);

    String returned = run(request).getHeader(RequestIdFilter.HEADER);

    assertThat(returned).isNotEqualTo(id);
    assertThat(UUID.fromString(returned)).isNotNull();
  }

  @Test
  void headerOf64Characters_isKept() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
    request.addHeader(RequestIdFilter.HEADER, "a".repeat(64));

    assertThat(run(request).getHeader(RequestIdFilter.HEADER)).isEqualTo("a".repeat(64));
  }

  @Test
  void headerLongerThan64_isReplaced() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
    request.addHeader(RequestIdFilter.HEADER, "a".repeat(65));

    assertThat(run(request).getHeader(RequestIdFilter.HEADER)).hasSize(36);
  }

  @Test
  void afterRequest_mdcIsCleared() throws Exception {
    run(new MockHttpServletRequest("GET", "/"));

    assertThat(MDC.get(LogFields.REQUEST_ID)).isNull();
  }

  @Test
  void completion_logsMethodRouteStatusAndDurationWithRequestId() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/orders/123");
    String email = TestData.email();
    request.setQueryString("email=" + email);
    request.addHeader(RequestIdFilter.HEADER, "abc-123");
    MockHttpServletResponse response = new MockHttpServletResponse();

    filter.doFilter(
        request,
        response,
        (req, res) -> {
          req.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/orders/{orderId}");
          ((MockHttpServletResponse) res).setStatus(201);
        });

    ILoggingEvent event = appender.list.getLast();
    Map<String, Object> fields = keyValues(event);
    assertThat(event.getFormattedMessage()).isEqualTo("Request completed");
    assertThat(event.getMDCPropertyMap()).containsEntry(LogFields.REQUEST_ID, "abc-123");
    assertThat(fields)
        .containsEntry("method", "POST")
        .containsEntry("route", "/orders/{orderId}")
        .containsEntry("status", 201)
        .containsKey("durationMs");
    assertThat(event.toString() + fields)
        .doesNotContain("123\"")
        .doesNotContain(email.substring(0, email.indexOf('@') + 1));
  }

  @Test
  void completion_namesTheTenantLeftOnTheRequest() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/menu");
    UUID tenantId = UUID.randomUUID();

    filter.doFilter(
        request,
        new MockHttpServletResponse(),
        (req, res) -> req.setAttribute(TenantContext.REQUEST_ATTRIBUTE, tenantId));

    assertThat(keyValues(appender.list.getLast())).containsEntry(LogFields.TENANT_ID, tenantId);
  }

  @Test
  void completion_withoutTenant_hasNoTenantField() throws Exception {
    run(new MockHttpServletRequest("GET", "/actuator/health"));

    assertThat(keyValues(appender.list.getLast())).doesNotContainKey(LogFields.TENANT_ID);
  }

  @Test
  void completion_whenChainThrows_isStillLogged() {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");

    try {
      filter.doFilter(
          request,
          new MockHttpServletResponse(),
          (req, res) -> {
            throw new ServletException("boom");
          });
    } catch (ServletException | IOException expected) {
      // The filter rethrows; the point is the log line and the cleared MDC.
    }

    assertThat(keyValues(appender.list.getLast())).containsEntry("route", "unmatched");
    assertThat(MDC.get(LogFields.REQUEST_ID)).isNull();
  }

  private MockHttpServletResponse run(MockHttpServletRequest request) throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(request, response, (req, res) -> {});
    return response;
  }

  private static Map<String, Object> keyValues(ILoggingEvent event) {
    return event.getKeyValuePairs().stream()
        .collect(Collectors.toMap(pair -> pair.key, (KeyValuePair pair) -> pair.value));
  }

  @Test
  void completion_infoDisabled_logsNothing() throws Exception {
    Level before = logger.getLevel();
    logger.setLevel(Level.WARN);
    try {
      filter.doFilter(
          new MockHttpServletRequest("GET", "/orders/1"),
          new MockHttpServletResponse(),
          (req, res) -> {});
    } finally {
      logger.setLevel(before);
    }

    assertThat(appender.list).isEmpty();
  }
}
