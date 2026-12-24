package dev.manish.dishpatch.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Every response header in the API contract says what type it is.
 *
 * <p>OpenAPI requires a header to carry a schema or content, and tools that generate clients refuse
 * a document without one.
 */
class ApiResponseHeadersTest {

  private static final Path CONTRACT = Path.of("docs", "api", "openapi.json");

  @Test
  void everyResponseHeader_hasSchemaOrContent() throws IOException {
    int headers = 0;
    List<String> untyped = new ArrayList<>();
    JsonNode paths = JsonMapper.shared().readTree(Files.readString(CONTRACT)).path("paths");
    for (var path : paths.properties()) {
      for (var operation : path.getValue().properties()) {
        for (var response : operation.getValue().path("responses").properties()) {
          for (var header : response.getValue().path("headers").properties()) {
            headers++;
            if (!isTyped(header.getValue())) {
              untyped.add(
                  "%s %s %s %s"
                      .formatted(
                          operation.getKey(), path.getKey(), response.getKey(), header.getKey()));
            }
          }
        }
      }
    }

    assertThat(headers).as("response headers in %s", CONTRACT).isPositive();
    assertThat(untyped).as("response headers with no type in %s", CONTRACT).isEmpty();
  }

  /** A schema without a type, such as one that only describes, says as little as no schema. */
  private static boolean isTyped(JsonNode header) {
    JsonNode schema = header.path("schema");
    return schema.has("type") || schema.has("$ref") || header.has("content") || header.has("$ref");
  }
}
