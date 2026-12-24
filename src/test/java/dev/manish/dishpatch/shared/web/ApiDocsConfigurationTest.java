package dev.manish.dishpatch.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.junit.jupiter.api.Test;
import org.springdoc.core.customizers.OpenApiCustomizer;

class ApiDocsConfigurationTest {

  private final OpenApiCustomizer customizer = new ApiDocsConfiguration().typedResponseHeaders();

  @Test
  void typedResponseHeaders_headerWithoutType_becomesString() {
    Header etag = new Header().description("Send it back in If-Match");

    customizer.customise(documentWith(new ApiResponse().addHeaderObject("ETag", etag)));

    assertThat(etag.getSchema()).isInstanceOf(StringSchema.class);
    assertThat(etag.getDescription()).isEqualTo("Send it back in If-Match");
  }

  @Test
  void typedResponseHeaders_headerThatNamesItsType_keepsIt() {
    IntegerSchema seconds = new IntegerSchema();
    Header retryAfter = new Header().schema(seconds);
    Header withContent = new Header().content(new Content());
    Header reference = new Header().$ref("#/components/headers/Shared");

    customizer.customise(
        documentWith(
            new ApiResponse()
                .addHeaderObject("Retry-After", retryAfter)
                .addHeaderObject("X-Content", withContent)
                .addHeaderObject("X-Shared", reference)));

    assertThat(retryAfter.getSchema()).isSameAs(seconds);
    assertThat(withContent.getSchema()).isNull();
    assertThat(reference.getSchema()).isNull();
  }

  @Test
  void typedResponseHeaders_documentWithMissingParts_isLeftAlone() {
    OpenAPI noResponses =
        new OpenAPI().paths(new Paths().addPathItem("/a", new PathItem().get(new Operation())));

    assertThatCode(
            () -> {
              customizer.customise(new OpenAPI());
              customizer.customise(noResponses);
              customizer.customise(documentWith(new ApiResponse()));
            })
        .doesNotThrowAnyException();
  }

  private static OpenAPI documentWith(ApiResponse response) {
    Operation operation =
        new Operation().responses(new ApiResponses().addApiResponse("200", response));
    return new OpenAPI().paths(new Paths().addPathItem("/a", new PathItem().get(operation)));
  }
}
