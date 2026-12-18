package dev.manish.dishpatch.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.error.Problems;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.web.multipart.MultipartResolver;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Checks the request size limits through the real server with the application's settings. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PostgresContainerConfiguration.class)
class RequestLimitsIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final int DEFAULT_LIMIT = 100 * 1024;

  @LocalServerPort private int port;
  @Autowired private ApplicationContext context;

  private final HttpClient client =
      HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();

  @Test
  void bodyOverTheDefaultLimit_isRefusedWith413BeforeSecurity() throws Exception {
    HttpResponse<String> response =
        send(
            HttpRequest.newBuilder(uri("/api/v1/orders"))
                .header("Content-Type", "application/json")
                .header(RequestIdFilter.HEADER, "it-limits-1")
                .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[DEFAULT_LIMIT + 1])));

    assertThat(response.statusCode()).isEqualTo(413);
    assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
    JsonNode problem = JSON.readTree(response.body());
    assertThat(problem.path(Problems.CODE).asString()).isEqualTo("PAYLOAD_TOO_LARGE");
    assertThat(problem.path("detail").asString()).contains("102400-byte limit");
    assertThat(problem.path(Problems.REQUEST_ID).asString()).isEqualTo("it-limits-1");
  }

  @Test
  void bodyAtTheDefaultLimit_passesOnToSecurity() throws Exception {
    HttpResponse<String> response =
        send(
            HttpRequest.newBuilder(uri("/api/v1/orders"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[DEFAULT_LIMIT])));

    assertThat(response.statusCode()).isEqualTo(403);
  }

  @Test
  void headersOverTheLimit_areRefusedByTheServer() throws Exception {
    HttpResponse<String> response =
        send(HttpRequest.newBuilder(uri("/api/v1/orders")).header("X-Padding", "a".repeat(9000)));

    assertThat(response.statusCode()).isEqualTo(400);
  }

  @Test
  void multipartParsing_isOff() {
    assertThat(context.getBeanNamesForType(MultipartResolver.class)).isEmpty();
  }

  private URI uri(String path) {
    return URI.create("http://127.0.0.1:" + port + path);
  }

  private HttpResponse<String> send(HttpRequest.Builder request)
      throws IOException, InterruptedException {
    return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }
}
