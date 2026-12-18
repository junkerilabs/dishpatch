package dev.manish.dishpatch.shared.api;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OpenApiContractRulesTest {

  @Test
  void violations_completeOperation_none() {
    assertThat(OpenApiContractRules.violations(document(completeOperation()))).isEmpty();
  }

  @Test
  void violations_publicOperationWithEmptySecurity_none() {
    OpenAPI openApi = document(completeOperation().security(List.of()));
    openApi.setSecurity(null);

    assertThat(OpenApiContractRules.violations(openApi)).isEmpty();
  }

  @Test
  void violations_bareOperation_listsEveryMissingPart() {
    OpenAPI openApi = document(new Operation());
    openApi.setSecurity(null);

    assertThat(OpenApiContractRules.violations(openApi))
        .containsExactlyInAnyOrder(
            "GET /api/v1/orders has no summary",
            "GET /api/v1/orders has no operationId",
            "GET /api/v1/orders has no tag",
            "GET /api/v1/orders has no security requirement",
            "GET /api/v1/orders has no success response",
            "GET /api/v1/orders has no 400 response",
            "GET /api/v1/orders has no 403 response",
            "GET /api/v1/orders has no default response");
  }

  @Test
  void violations_successAndBodyWithoutSchemaOrExample_areReported() {
    Operation operation = completeOperation();
    operation.getResponses().put("200", new ApiResponse().content(json(new MediaType())));
    operation.requestBody(new RequestBody().content(new Content()));

    assertThat(OpenApiContractRules.violations(document(operation)))
        .containsExactlyInAnyOrder(
            "GET /api/v1/orders 200 response (application/json) has no schema",
            "GET /api/v1/orders 200 response (application/json) has no example",
            "GET /api/v1/orders request body has no content");
  }

  @Test
  void violations_exampleOnTheSchema_counts() {
    Operation operation = completeOperation();
    ObjectSchema schema = new ObjectSchema();
    schema.setExample(Map.of("id", "42"));
    operation
        .getResponses()
        .put("200", new ApiResponse().content(json(new MediaType().schema(schema))));

    assertThat(OpenApiContractRules.violations(document(operation))).isEmpty();
  }

  @Test
  void violations_missingVersionAndScheme_areReported() {
    OpenAPI openApi = new OpenAPI().info(new Info());

    assertThat(OpenApiContractRules.violations(openApi))
        .containsExactly("info.version is missing", "the bearerAuth security scheme is missing");
  }

  @Test
  void violations_noContentSuccess_isAllowed() {
    Operation operation = completeOperation();
    operation.getResponses().remove("200");
    operation.getResponses().put("204", new ApiResponse().description("Deleted"));

    assertThat(OpenApiContractRules.violations(document(operation))).isEmpty();
  }

  private static OpenAPI document(Operation operation) {
    return new OpenAPI()
        .info(new Info().version("1.0.0"))
        .components(
            new Components()
                .addSecuritySchemes(
                    OpenApiConfiguration.BEARER_SCHEME,
                    new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer")))
        .addSecurityItem(new SecurityRequirement().addList(OpenApiConfiguration.BEARER_SCHEME))
        .paths(new Paths().addPathItem("/api/v1/orders", new PathItem().get(operation)));
  }

  private static Operation completeOperation() {
    MediaType media = new MediaType().schema(new ObjectSchema()).example(Map.of("id", "42"));
    ApiResponses responses = new ApiResponses();
    responses.put("200", new ApiResponse().description("The orders").content(json(media)));
    responses.put("400", new ApiResponse().$ref("#/components/responses/BadRequest"));
    responses.put("403", new ApiResponse().$ref("#/components/responses/Forbidden"));
    responses.put("default", new ApiResponse().$ref("#/components/responses/UnexpectedError"));
    return new Operation()
        .summary("List orders")
        .operationId("listOrders")
        .addTagsItem("Orders")
        .responses(responses);
  }

  private static Content json(MediaType media) {
    return new Content().addMediaType("application/json", media);
  }
}
