package dev.manish.dishpatch.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

import dev.manish.dishpatch.shared.web.RequestIdFilter;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Checks the real logging setup: JSON lines, request correlation and masking. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class StructuredLoggingIT {

  private static final Logger LOG = LoggerFactory.getLogger(StructuredLoggingIT.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired private MockMvc mockMvc;

  @Test
  void request_isCorrelatedAndLoggedAsJson(CapturedOutput output) throws Exception {
    mockMvc
        .perform(get("/anything").header(RequestIdFilter.HEADER, "it-request-1"))
        .andExpect(header().string(RequestIdFilter.HEADER, "it-request-1"));

    JsonNode line =
        jsonLines(output).stream()
            .filter(node -> "Request completed".equals(node.path("message").asString()))
            .filter(node -> "it-request-1".equals(node.path("requestId").asString()))
            .findFirst()
            .orElseThrow();
    assertThat(line.path("@timestamp").asString()).isNotBlank();
    assertThat(line.path("level").asString()).isEqualTo("INFO");
    assertThat(line.path("logger_name").asString()).isEqualTo(RequestIdFilter.class.getName());
    assertThat(line.path("method").asString()).isEqualTo("GET");
    assertThat(line.path("status").asInt()).isEqualTo(401);
    assertThat(line.path("durationMs").isNumber()).isTrue();
    assertThat(line.path("traceId").asString()).matches("[0-9a-f]{32}");
    assertThat(line.path("spanId").asString()).matches("[0-9a-f]{16}");
  }

  @Test
  void sensitiveValues_neverReachTheLog(CapturedOutput output) {
    String password = TestData.password();
    String bearer = TestData.secret("", 40);
    String email = TestData.email();
    LOG.atWarn()
        .addKeyValue("customerEmail", email)
        .log(
            ("Payment retry for card 4242 4242 4242 4242, phone +44 20 7946 0958, password=%s,"
                    + " Authorization: Bearer %s")
                .formatted(password, bearer));
    String apiKey = TestData.secret("sk_live_", 24);
    LOG.error(
        "Upstream call failed",
        new IllegalStateException("token=%s for %s".formatted(apiKey, email)));

    String logged = output.getOut();
    assertThat(logged)
        .contains("Payment retry for card [masked]")
        .contains("Upstream call failed")
        .doesNotContain("4242 4242 4242 4242")
        .doesNotContain("7946 0958")
        .doesNotContain(password)
        .doesNotContain(bearer)
        .doesNotContain(apiKey)
        .doesNotContain(email);
  }

  private static List<JsonNode> jsonLines(CapturedOutput output) {
    return output
        .getOut()
        .lines()
        .filter(line -> line.startsWith("{"))
        .map(JSON::readTree)
        .toList();
  }
}
