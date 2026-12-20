package dev.manish.dishpatch.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Every operation in the API contract has a specific, unique id.
 *
 * <p>Springdoc names each operation in the API contract after its controller method. Generic names
 * such as {@code get} or {@code list} collide across controllers and come out as {@code get_1},
 * {@code get_2}, which change as endpoints are added and break generated clients. Each controller
 * method therefore has a name that says what it does, like {@code getProfile}.
 */
class ApiOperationIdsTest {

  private static final Path CONTRACT = Path.of("docs", "api", "openapi.json");

  private static final Set<String> GENERIC =
      Set.of("get", "list", "create", "update", "delete", "patch", "put", "post", "search");

  @Test
  void everyOperationId_isSpecificAndUnique() throws IOException {
    List<String> ids = new ArrayList<>();
    JsonNode paths = JsonMapper.shared().readTree(Files.readString(CONTRACT)).get("paths");
    paths.forEach(path ->
        path.forEach(operation -> {
          JsonNode id = operation.get("operationId");
          if (id != null) {
            ids.add(id.asString());
          }
        }));

    assertThat(ids)
        .as("operationIds in %s come from controller method names", CONTRACT)
        .isNotEmpty()
        .doesNotHaveDuplicates()
        .noneMatch(GENERIC::contains)
        .noneMatch(id -> id.matches(".*_\\d+"));
  }
}
