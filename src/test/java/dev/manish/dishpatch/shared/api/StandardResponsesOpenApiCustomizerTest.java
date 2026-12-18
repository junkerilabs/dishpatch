package dev.manish.dishpatch.shared.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StandardResponsesOpenApiCustomizerTest {

  private final StandardResponsesOpenApiCustomizer customizer =
      new StandardResponsesOpenApiCustomizer();

  @Test
  void customise_emptyDocument_addsSharedResponsesAndHeader() {
    OpenAPI openApi = new OpenAPI();

    customizer.customise(openApi);

    assertThat(openApi.getComponents().getResponses())
        .containsOnlyKeys(
            "BadRequest",
            "Forbidden",
            "NotFound",
            "ContentTooLarge",
            "UnsupportedMediaType",
            "UnexpectedError");
    assertThat(openApi.getComponents().getHeaders().get("X-Request-Id").getRequired()).isTrue();
  }

  @Test
  void customise_listOperation_getsBadRequestForbiddenAndDefault() {
    Operation list = new Operation().responses(ok());
    OpenAPI openApi = document("/api/v1/orders", new PathItem().get(list));

    customizer.customise(openApi);

    assertThat(list.getResponses()).containsOnlyKeys("200", "400", "403", "default");
    assertThat(list.getResponses().get("default").get$ref())
        .isEqualTo("#/components/responses/UnexpectedError");
    assertThat(list.getResponses().get("200").getHeaders().get("X-Request-Id").get$ref())
        .isEqualTo("#/components/headers/X-Request-Id");
  }

  @Test
  void customise_pathWithVariable_getsNotFound() {
    Operation read = new Operation().responses(ok());
    OpenAPI openApi = document("/api/v1/orders/{orderId}", new PathItem().get(read));

    customizer.customise(openApi);

    assertThat(read.getResponses()).containsKey("404");
  }

  @Test
  void customise_operationWithBody_getsSizeAndMediaTypeErrors() {
    Operation create = new Operation().requestBody(new RequestBody()).responses(ok());
    OpenAPI openApi = document("/api/v1/orders", new PathItem().post(create));

    customizer.customise(openApi);

    assertThat(create.getResponses()).containsKeys("413", "415").doesNotContainKey("404");
  }

  @Test
  void customise_declaredResponse_isKept() {
    ApiResponse own = new ApiResponse().description("No order with this id for this restaurant");
    ApiResponses responses = ok();
    responses.put("404", own);
    Operation read = new Operation().responses(responses);
    OpenAPI openApi = document("/api/v1/orders/{orderId}", new PathItem().get(read));

    customizer.customise(openApi);

    assertThat(read.getResponses().get("404")).isSameAs(own);
    assertThat(own.getHeaders()).containsKey("X-Request-Id");
  }

  @Test
  void customise_referencedResponse_isLeftAsReference() {
    ApiResponses responses = new ApiResponses();
    responses.put("200", new ApiResponse().$ref("#/components/responses/OrderList"));
    Operation list = new Operation().responses(responses);
    OpenAPI openApi = document("/api/v1/orders", new PathItem().get(list));

    customizer.customise(openApi);

    assertThat(list.getResponses().get("200").getHeaders()).isNull();
  }

  @Test
  void customise_responseWithHeaders_keepsThemAndAddsRequestIdOnce() {
    Header location = new Header().description("The new order");
    Header ownRequestId = new Header().description("Declared by the controller");
    ApiResponse created =
        new ApiResponse().description("Created").addHeaderObject("Location", location);
    ApiResponse accepted =
        new ApiResponse().description("Accepted").addHeaderObject("X-Request-Id", ownRequestId);
    ApiResponses responses = new ApiResponses();
    responses.put("201", created);
    responses.put("202", accepted);
    Operation create = new Operation().responses(responses);
    OpenAPI openApi = document("/api/v1/orders", new PathItem().post(create));

    customizer.customise(openApi);

    assertThat(created.getHeaders()).containsKeys("Location", "X-Request-Id");
    assertThat(accepted.getHeaders()).containsOnlyKeys("X-Request-Id");
    assertThat(accepted.getHeaders().get("X-Request-Id")).isSameAs(ownRequestId);
  }

  @Test
  void customise_operationWithoutResponses_getsTheStandardOnes() {
    Operation bare = new Operation();
    OpenAPI openApi = document("/api/v1/ping", new PathItem().get(bare));

    customizer.customise(openApi);

    assertThat(bare.getResponses()).containsOnlyKeys("400", "403", "default");
  }

  @Test
  void standardResponses_validationExample_listsTheRejectedValue() {
    MediaType media =
        StandardResponsesOpenApiCustomizer.standardResponses()
            .get("BadRequest")
            .getContent()
            .get("application/problem+json");
    Example example = media.getExamples().get("validationFailed");

    assertThat(media.getSchema().get$ref()).isEqualTo("#/components/schemas/Problem");
    assertThat(example.getValue())
        .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
        .containsEntry("code", "VALIDATION_FAILED")
        .containsEntry("status", 400)
        .containsEntry("type", PlatformErrorCode.VALIDATION_FAILED.type().toString())
        .containsKey("errors");
  }

  @Test
  void standardResponses_everyExample_carriesTheCodeOfItsStatus() {
    StandardResponsesOpenApiCustomizer.standardResponses()
        .values()
        .forEach(response ->
            response
                .getContent()
                .get("application/problem+json")
                .getExamples()
                .values()
                .forEach(example -> {
                  Map<?, ?> value = (Map<?, ?>) example.getValue();
                  PlatformErrorCode code = PlatformErrorCode.valueOf((String) value.get("code"));
                  assertThat(value.get("status")).isEqualTo(code.status().value());
                  assertThat(value.get("title")).isEqualTo(code.title());
                  assertThat(value.get("requestId")).isNotNull();
                }));
  }

  private static OpenAPI document(String path, PathItem item) {
    return new OpenAPI().paths(new Paths().addPathItem(path, item));
  }

  private static ApiResponses ok() {
    ApiResponses responses = new ApiResponses();
    responses.put("200", new ApiResponse().description("OK"));
    return responses;
  }
}
