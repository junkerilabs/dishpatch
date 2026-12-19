package dev.manish.dishpatch.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

class OpenApiContractTest {

  private static final MediaType PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON;

  private final OpenApiContract contract =
      new OpenApiContract(Path.of("src", "test", "resources", "openapi", "contract-fixture.json"));

  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new FixtureController()).build();

  private final RestTestClient client =
      RestTestClient.bindToController(new FixtureController()).build();

  @RestController
  static class FixtureController {

    @GetMapping("/menus/{id}")
    ResponseEntity<String> menu(@PathVariable String id) {
      return switch (id) {
        case "1" -> json(HttpStatus.OK, "{\"id\":1,\"name\":\"Lunch\",\"note\":null}");
        case "2" -> json(HttpStatus.OK, "{\"id\":\"two\",\"name\":\"Lunch\"}");
        case "3" -> json(HttpStatus.OK, "{\"id\":3,\"name\":\"Lunch\",\"secret\":\"x\"}");
        case "4" -> ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body("Lunch");
        case "5" -> ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).build();
        default ->
            ResponseEntity.status(HttpStatus.NOT_FOUND)
                .contentType(PROBLEM_JSON)
                .body("{\"status\":404}");
      };
    }

    @DeleteMapping("/menus/{id}")
    ResponseEntity<Void> remove(@PathVariable String id) {
      return "7".equals(id)
          ? ResponseEntity.accepted().build()
          : ResponseEntity.noContent().build();
    }

    @PostMapping("/menus/{id}")
    ResponseEntity<Void> update() {
      return ResponseEntity.noContent().build();
    }

    @GetMapping("/greetings")
    ResponseEntity<String> greeting() {
      return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body("hello");
    }

    @GetMapping("/undocumented")
    ResponseEntity<String> undocumented() {
      return ResponseEntity.ok("{}");
    }

    private static ResponseEntity<String> json(HttpStatus status, String body) {
      return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
    }
  }

  private void expectMatch(RequestBuilder request) throws Exception {
    mvc.perform(request).andExpect(contract.matches());
  }

  @Test
  void get_bodyMatchesReferencedSchema_passes() {
    assertThatNoException().isThrownBy(() -> expectMatch(get("/menus/1")));
  }

  @Test
  void get_fieldHasWrongType_failsWithTheField() {
    assertThatThrownBy(() -> expectMatch(get("/menus/2")))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("GET /menus/{id} does not match the OpenAPI document")
        .hasMessageContaining("/id");
  }

  @Test
  void get_undocumentedField_fails() {
    assertThatThrownBy(() -> expectMatch(get("/menus/3")))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("does not match the OpenAPI document")
        .hasMessageContaining("secret");
  }

  @Test
  void get_undocumentedMediaType_fails() {
    assertThatThrownBy(() -> expectMatch(get("/menus/4")))
        .isInstanceOf(AssertionError.class)
        .hasMessage("No text/plain schema for status 200 of GET /menus/{id}");
  }

  @Test
  void get_emptyBodyWhereOneIsDocumented_fails() {
    assertThatThrownBy(() -> expectMatch(get("/menus/5")))
        .isInstanceOf(AssertionError.class)
        .hasMessage("Status 200 of GET /menus/{id} documents a body, but the response is empty");
  }

  @Test
  void get_statusCoveredByDefault_matchesTheDefaultSchema() {
    assertThatNoException().isThrownBy(() -> expectMatch(get("/menus/404")));
  }

  @Test
  void get_wildcardMediaType_checksPlainTextAsString() {
    assertThatNoException().isThrownBy(() -> expectMatch(get("/greetings")));
  }

  @Test
  void delete_emptyBodyWithDocumentedStatus_passes() {
    assertThatNoException().isThrownBy(() -> expectMatch(delete("/menus/1")));
  }

  @Test
  void delete_undocumentedStatus_fails() {
    assertThatThrownBy(() -> expectMatch(delete("/menus/7")))
        .isInstanceOf(AssertionError.class)
        .hasMessage("Status 202 of DELETE /menus/{id} is not in the OpenAPI document");
  }

  @Test
  void post_undocumentedOperation_fails() {
    assertThatThrownBy(() -> expectMatch(post("/menus/1")))
        .isInstanceOf(AssertionError.class)
        .hasMessage("POST /menus/{id} is not in the OpenAPI document");
  }

  @Test
  void get_undocumentedRoute_fails() {
    assertThatThrownBy(() -> expectMatch(get("/undocumented")))
        .isInstanceOf(AssertionError.class)
        .hasMessage("GET /undocumented is not in the OpenAPI document");
  }

  @Test
  void get_noHandler_fails() {
    assertThatThrownBy(() -> expectMatch(get("/nothing-here")))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("No handler mapping");
  }

  @Test
  void exchange_bodyMatchesSchema_passesAndLeavesTheBodyReadable() {
    client
        .get()
        .uri("/menus/1")
        .exchange()
        .expectAll(contract.conforms())
        .expectBody()
        .jsonPath("$.name")
        .isEqualTo("Lunch");
  }

  @Test
  void exchange_fieldHasWrongType_failsWithTheTemplate() {
    var response = client.get().uri("/menus/2").exchange();

    assertThatThrownBy(() -> response.expectAll(contract.conforms()))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("GET /menus/{id} does not match the OpenAPI document")
        .hasMessageContaining("/id");
  }

  @Test
  void exchange_emptyBodyWithDocumentedStatus_passes() {
    var response = client.delete().uri("/menus/1").exchange();

    assertThatNoException().isThrownBy(() -> response.expectAll(contract.conforms()));
  }

  @Test
  void exchange_undocumentedStatus_fails() {
    var response = client.delete().uri("/menus/7").exchange();

    assertThatThrownBy(() -> response.expectAll(contract.conforms()))
        .isInstanceOf(AssertionError.class)
        .hasMessage("Status 202 of DELETE /menus/{id} is not in the OpenAPI document");
  }

  @Test
  void exchange_literalPath_winsOverTemplate() {
    // Served by /menus/{id} as a 404, but /menus/today is documented as its own path.
    var response = client.get().uri("/menus/today").exchange();

    assertThatThrownBy(() -> response.expectAll(contract.conforms()))
        .isInstanceOf(AssertionError.class)
        .hasMessage("Status 404 of GET /menus/today is not in the OpenAPI document");
  }

  @Test
  void exchange_undocumentedPath_fails() {
    var response = client.get().uri("/undocumented").exchange();

    assertThatThrownBy(() -> response.expectAll(contract.conforms()))
        .isInstanceOf(AssertionError.class)
        .hasMessage("GET /undocumented is not in the OpenAPI document");
  }

  @Test
  void committedDocument_usesOpenApi31_soTheValidatorDialectFits() {
    String version =
        JsonMapper.shared()
            .readTree(OpenApiContract.COMMITTED_DOCUMENT.toFile())
            .path("openapi")
            .asString();

    assertThat(version).startsWith("3.1.");
  }
}
