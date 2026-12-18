package dev.manish.dishpatch.shared.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.error.Problems;
import dev.manish.dishpatch.shared.web.RequestIdFilter;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import jakarta.servlet.Filter;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Checks problem details through the real server, filters and error page included. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({PostgresContainerConfiguration.class, ProblemDetailsIT.FailingFilter.class})
@ExtendWith(OutputCaptureExtension.class)
class ProblemDetailsIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PROBLEM_JSON = "application/problem+json";

  @LocalServerPort private int port;

  private final HttpClient client =
      HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();

  @Test
  void deniedRequest_answersWithProblemCarryingTheRequestId() throws Exception {
    HttpResponse<String> response = get("/api/v1/orders", "it-problem-1");

    assertThat(response.statusCode()).isEqualTo(403);
    assertThat(response.headers().firstValue("Content-Type")).hasValue(PROBLEM_JSON);
    JsonNode problem = JSON.readTree(response.body());
    assertThat(problem.path(Problems.CODE).asString()).isEqualTo("ACCESS_DENIED");
    assertThat(problem.path(Problems.REQUEST_ID).asString()).isEqualTo("it-problem-1");
    assertThat(response.headers().firstValue(RequestIdFilter.HEADER)).hasValue("it-problem-1");
  }

  @Test
  void filterFailure_answersThroughTheErrorPageWithGenericProblem(CapturedOutput output)
      throws Exception {
    HttpResponse<String> response = get(FailingFilter.PATH, "it-problem-2");

    assertThat(response.statusCode()).isEqualTo(500);
    assertThat(response.headers().firstValue("Content-Type")).hasValue(PROBLEM_JSON);
    JsonNode problem = JSON.readTree(response.body());
    assertThat(problem.path(Problems.CODE).asString()).isEqualTo("INTERNAL_ERROR");
    assertThat(problem.path("detail").asString()).isEqualTo(Problems.GENERIC_DETAIL);
    assertThat(problem.path("instance").asString()).isEqualTo(FailingFilter.PATH);
    assertThat(problem.path(Problems.REQUEST_ID).asString()).isEqualTo("it-problem-2");
    assertThat(response.body()).doesNotContain(FailingFilter.SECRET);
    assertThat(output).contains(FailingFilter.SECRET);
  }

  @Test
  void errorPathRequestedDirectly_isRefused() throws Exception {
    HttpResponse<String> response = get("/error", "it-problem-3");

    assertThat(response.statusCode()).isEqualTo(403);
    assertThat(JSON.readTree(response.body()).path(Problems.CODE).asString())
        .isEqualTo("ACCESS_DENIED");
  }

  private HttpResponse<String> get(String path, String requestId)
      throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .header(RequestIdFilter.HEADER, requestId)
            .GET()
            .build();
    return client.send(request, HttpResponse.BodyHandlers.ofString());
  }

  /** A filter that fails before any controller runs, as a broken filter would. */
  @TestConfiguration(proxyBeanMethods = false)
  static class FailingFilter {

    static final String PATH = "/it-failing-filter";
    static final String SECRET = "filter-failure-secret";

    @Bean
    FilterRegistrationBean<Filter> failingFilter() {
      Filter filter =
          (request, response, chain) -> {
            throw new IllegalStateException(SECRET);
          };
      FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(filter);
      registration.addUrlPatterns(PATH);
      registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
      return registration;
    }
  }
}
