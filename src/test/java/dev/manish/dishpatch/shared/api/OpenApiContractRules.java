package dev.manish.dishpatch.shared.api;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.responses.ApiResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The rules every operation in the published contract follows, so the UI team can build and mock
 * against it before an endpoint exists. Applied to the live document by {@code OpenApiContractIT}.
 */
final class OpenApiContractRules {

  private OpenApiContractRules() {}

  /**
   * Lists every rule the document breaks.
   *
   * @param openApi the document
   * @return one line per broken rule, empty when the document is fine
   */
  static List<String> violations(OpenAPI openApi) {
    List<String> violations = new ArrayList<>();
    if (openApi.getInfo() == null || isBlank(openApi.getInfo().getVersion())) {
      violations.add("info.version is missing");
    }
    if (openApi.getComponents() == null
        || openApi.getComponents().getSecuritySchemes() == null
        || !openApi
            .getComponents()
            .getSecuritySchemes()
            .containsKey(OpenApiConfiguration.BEARER_SCHEME)) {
      violations.add("the " + OpenApiConfiguration.BEARER_SCHEME + " security scheme is missing");
    }
    boolean securedByDefault = openApi.getSecurity() != null && !openApi.getSecurity().isEmpty();
    if (openApi.getPaths() != null) {
      openApi
          .getPaths()
          .forEach((path, item) ->
              item.readOperationsMap()
                  .forEach((method, operation) ->
                      checkOperation(
                          method + " " + path, operation, securedByDefault, violations)));
    }
    return violations;
  }

  private static void checkOperation(
      String name, Operation operation, boolean securedByDefault, List<String> violations) {
    if (isBlank(operation.getSummary())) {
      violations.add(name + " has no summary");
    }
    if (isBlank(operation.getOperationId())) {
      violations.add(name + " has no operationId");
    }
    if (operation.getTags() == null || operation.getTags().isEmpty()) {
      violations.add(name + " has no tag");
    }
    if (operation.getSecurity() == null && !securedByDefault) {
      violations.add(name + " has no security requirement");
    }
    if (operation.getRequestBody() != null) {
      checkContent(name + " request body", operation.getRequestBody().getContent(), violations);
    }
    Map<String, ApiResponse> responses =
        operation.getResponses() == null ? Map.of() : operation.getResponses();
    List<String> successes =
        responses.keySet().stream().filter(status -> status.startsWith("2")).toList();
    if (successes.isEmpty()) {
      violations.add(name + " has no success response");
    }
    for (String status : successes) {
      ApiResponse response = responses.get(status);
      if (response.get$ref() == null && response.getContent() != null) {
        checkContent(name + " " + status + " response", response.getContent(), violations);
      }
    }
    for (String status : List.of("400", "403", "default")) {
      if (!responses.containsKey(status)) {
        violations.add(name + " has no " + status + " response");
      }
    }
  }

  private static void checkContent(String name, Content content, List<String> violations) {
    if (content == null || content.isEmpty()) {
      violations.add(name + " has no content");
      return;
    }
    content.forEach((mediaType, media) -> {
      if (media.getSchema() == null) {
        violations.add(name + " (" + mediaType + ") has no schema");
      }
      if (!hasExample(media)) {
        violations.add(name + " (" + mediaType + ") has no example");
      }
    });
  }

  private static boolean hasExample(MediaType media) {
    return media.getExample() != null
        || (media.getExamples() != null && !media.getExamples().isEmpty())
        || (media.getSchema() != null
            && (media.getSchema().getExample() != null
                || (media.getSchema().getExamples() != null
                    && !media.getSchema().getExamples().isEmpty())));
  }

  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }
}
