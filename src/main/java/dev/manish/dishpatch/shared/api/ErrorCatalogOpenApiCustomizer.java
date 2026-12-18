package dev.manish.dishpatch.shared.api;

import dev.manish.dishpatch.shared.error.ErrorCatalog;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.Problems;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.stereotype.Component;

/**
 * Publishes the error model in the OpenAPI document: a {@value #SCHEMA_NAME} schema for problem
 * details whose {@code code} lists every code, and an {@value #CATALOGUE_EXTENSION} extension with
 * each code's status, title and type, so the UI can handle errors from the contract alone.
 */
@Component
public class ErrorCatalogOpenApiCustomizer implements OpenApiCustomizer {

  /** Name of the problem details schema. */
  static final String SCHEMA_NAME = "Problem";

  /** Extension on the schema listing every code. */
  static final String CATALOGUE_EXTENSION = "x-error-codes";

  /** The codes to publish. */
  private final ErrorCatalog catalog;

  /**
   * Creates the customizer.
   *
   * @param catalog every code the application can return
   */
  public ErrorCatalogOpenApiCustomizer(ErrorCatalog catalog) {
    this.catalog = catalog;
  }

  @Override
  public void customise(OpenAPI openApi) {
    Components components = openApi.getComponents();
    if (components == null) {
      components = new Components();
      openApi.setComponents(components);
    }
    components.addSchemas(SCHEMA_NAME, problemSchema());
  }

  /**
   * The schema of a problem response, with the code limited to the catalogue.
   *
   * @return the schema
   */
  private Schema<Object> problemSchema() {
    List<String> codes = catalog.codes().stream().map(ErrorCode::name).toList();
    StringSchema code = new StringSchema();
    code.setEnum(codes);
    code.setDescription("Stable, machine-readable error code. Clients branch on this value.");

    Schema<Object> problem = new ObjectSchema();
    problem.setDescription(
        "RFC 9457 problem details, sent as application/problem+json with every error response.");
    problem.addProperty("type", new StringSchema().format("uri-reference"));
    problem.addProperty("title", new StringSchema());
    problem.addProperty("status", new IntegerSchema());
    problem.addProperty("detail", new StringSchema());
    problem.addProperty("instance", new StringSchema().format("uri-reference"));
    problem.addProperty(Problems.CODE, code);
    problem.addProperty(
        Problems.REQUEST_ID,
        new StringSchema().description("The correlation id, also sent as X-Request-Id."));
    problem.addProperty(Problems.ERRORS, fieldErrors());
    problem.setRequired(List.of("type", "title", "status", Problems.CODE));
    problem.addExtension(CATALOGUE_EXTENSION, catalogue());
    return problem;
  }

  /**
   * The {@code errors} list of a validation problem.
   *
   * @return the array schema of field, code and message entries
   */
  private static Schema<?> fieldErrors() {
    Schema<Object> entry = new ObjectSchema();
    entry.addProperty(
        "field",
        new StringSchema()
            .description(
                "Path of the rejected value, such as lines[0].quantity, or the parameter name."
                    + " Absent when the rule covers the whole request."));
    entry.addProperty(
        "code", new StringSchema().description("The rule that failed, such as NotBlank or Size."));
    entry.addProperty("message", new StringSchema().description("What is wrong with the value."));
    entry.setRequired(List.of("code", "message"));
    ArraySchema errors = new ArraySchema();
    errors.setItems(entry);
    errors.setDescription("Each rejected value; present on VALIDATION_FAILED problems only.");
    return errors;
  }

  /**
   * One entry per code, for the {@value #CATALOGUE_EXTENSION} extension.
   *
   * @return the entries, sorted by code
   */
  private List<Map<String, Object>> catalogue() {
    return catalog.codes().stream().map(ErrorCatalogOpenApiCustomizer::entry).toList();
  }

  /**
   * The published facts about one code.
   *
   * @param code the code
   * @return its code, status, title and type
   */
  private static Map<String, Object> entry(ErrorCode code) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("code", code.name());
    entry.put("status", code.status().value());
    entry.put("title", code.title());
    entry.put("type", code.type().toString());
    return entry;
  }
}
