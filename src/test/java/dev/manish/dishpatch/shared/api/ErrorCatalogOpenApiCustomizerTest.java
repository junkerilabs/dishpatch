package dev.manish.dishpatch.shared.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.error.ErrorCatalog;
import dev.manish.dishpatch.shared.error.ErrorCodeSet;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ErrorCatalogOpenApiCustomizerTest {

  private final ErrorCatalogOpenApiCustomizer customizer =
      new ErrorCatalogOpenApiCustomizer(
          new ErrorCatalog(List.of(ErrorCodeSet.of(PlatformErrorCode.class))));

  @Test
  void customise_emptyDocument_addsProblemSchemaWithEveryCode() {
    OpenAPI openApi = new OpenAPI();

    customizer.customise(openApi);

    Schema<?> problem = openApi.getComponents().getSchemas().get("Problem");
    assertThat(problem).isNotNull();
    assertThat(problem.getRequired()).containsExactlyInAnyOrder("type", "title", "status", "code");
    assertThat(problem.getProperties())
        .containsKeys("type", "title", "status", "detail", "instance", "code", "requestId");
    Schema<?> code = problem.getProperties().get("code");
    List<String> codes = code.getEnum().stream().map(String::valueOf).toList();
    assertThat(codes)
        .hasSize(PlatformErrorCode.values().length)
        .contains("INTERNAL_ERROR", "NOT_FOUND", "VALIDATION_FAILED");
  }

  @Test
  void customise_emptyDocument_describesTheValidationErrorsList() {
    OpenAPI openApi = new OpenAPI();

    customizer.customise(openApi);

    Schema<?> problem = openApi.getComponents().getSchemas().get("Problem");
    Schema<?> errors = problem.getProperties().get("errors");
    assertThat(errors.getType()).isEqualTo("array");
    assertThat(errors.getItems().getProperties()).containsOnlyKeys("field", "code", "message");
    assertThat(errors.getItems().getRequired()).containsExactlyInAnyOrder("code", "message");
  }

  @Test
  void customise_emptyDocument_publishesEachCodesStatusTitleAndType() {
    OpenAPI openApi = new OpenAPI();

    customizer.customise(openApi);

    Object catalogue =
        openApi
            .getComponents()
            .getSchemas()
            .get("Problem")
            .getExtensions()
            .get(ErrorCatalogOpenApiCustomizer.CATALOGUE_EXTENSION);
    Map<String, Object> expected =
        Map.of(
            "code", "METHOD_NOT_ALLOWED",
            "status", 405,
            "title", "Method not allowed",
            "type", "/problems/method-not-allowed");
    assertThat(catalogue).isInstanceOf(List.class);
    List<?> entries = (List<?>) catalogue;
    assertThat(entries).hasSize(PlatformErrorCode.values().length);
    assertThat(entries.stream().anyMatch(expected::equals)).isTrue();
  }

  @Test
  void customise_existingComponents_keepsOtherSchemas() {
    OpenAPI openApi = new OpenAPI().components(new Components());
    openApi.getComponents().addSchemas("Order", new StringSchema());

    customizer.customise(openApi);

    assertThat(openApi.getComponents().getSchemas()).containsKeys("Order", "Problem");
  }
}
