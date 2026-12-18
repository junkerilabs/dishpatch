package dev.manish.dishpatch.support.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.support.contract.OpenApiResponseValidator.ObservedResponse;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OpenApiResponseValidatorTest {

  private static final String DOCUMENT =
      """
      {
        "openapi": "3.1.0",
        "paths": {
          "/api/v1/orders/{orderId}": {
            "get": {
              "responses": {
                "200": {
                  "description": "The order",
                  "headers": {"X-Request-Id": {"$ref": "#/components/headers/X-Request-Id"}},
                  "content": {
                    "application/json": {"schema": {"$ref": "#/components/schemas/Order"}}
                  }
                },
                "4XX": {"$ref": "#/components/responses/Problem"},
                "default": {"$ref": "#/components/responses/Problem"}
              }
            },
            "delete": {
              "responses": {
                "204": {
                  "description": "Deleted",
                  "headers": {"X-Retry-After": {"schema": {"type": "integer"}}}
                }
              }
            }
          },
          "/api/v1/orders/export": {
            "get": {
              "responses": {
                "200": {
                  "description": "Orders as CSV or JSON",
                  "headers": {"X-Partial": {"schema": {"type": "boolean"}}},
                  "content": {"text/csv": {"schema": {"type": "string"}}, "application/*": {}}
                }
              }
            }
          },
          "/api/v1/loop": {"get": {"responses": {"200": {"$ref": "#/components/responses/Loop"}}}},
          "/api/v1/far": {
            "get": {"responses": {"200": {"$ref": "https://example.invalid/responses.json"}}}
          }
        },
        "components": {
          "headers": {
            "X-Request-Id": {"required": true, "schema": {"type": "string", "minLength": 3}}
          },
          "schemas": {
            "Order": {
              "type": "object",
              "required": ["id", "total", "placedAt"],
              "properties": {
                "id": {"type": "string"},
                "total": {"type": "string", "pattern": "^[0-9]+\\\\.[0-9]{2}$"},
                "placedAt": {"type": "string", "format": "date-time"}
              }
            },
            "Problem": {
              "type": "object",
              "required": ["status"],
              "properties": {"status": {"type": "integer"}}
            }
          },
          "responses": {
            "Problem": {
              "description": "A problem",
              "content": {
                "application/problem+json": {"schema": {"$ref": "#/components/schemas/Problem"}}
              }
            },
            "Loop": {"$ref": "#/components/responses/Loop"}
          }
        }
      }
      """;

  private static final String ORDER =
      "{\"id\":\"o-1\",\"total\":\"12.50\",\"placedAt\":\"2026-12-18T09:15:00.000Z\"}";

  private final OpenApiResponseValidator validator = OpenApiResponseValidator.forDocument(DOCUMENT);

  private static ObservedResponse response(
      String method,
      String path,
      int status,
      String contentType,
      Map<String, String> headers,
      String body) {
    return new ObservedResponse(method, path, status, contentType, headers::get, body);
  }

  private static ObservedResponse order(String body) {
    return response(
        "GET",
        "/api/v1/orders/o-1",
        200,
        "application/json",
        Map.of("X-Request-Id", "req-1"),
        body);
  }

  @Test
  void violations_conformingResponse_isEmpty() {
    assertThat(validator.violations(order(ORDER))).isEmpty();
  }

  @Test
  void violations_queryString_isIgnoredWhenMatchingThePath() {
    ObservedResponse withQuery =
        response(
            "GET",
            "/api/v1/orders/o-1?expand=lines",
            200,
            "application/json;charset=UTF-8",
            Map.of("X-Request-Id", "req-1"),
            ORDER);

    assertThat(validator.violations(withQuery)).isEmpty();
  }

  @Test
  void violations_bodyBreaksTheSchema_listsEveryField() {
    String broken = "{\"id\":7,\"total\":\"12.5\",\"placedAt\":\"yesterday\"}";

    assertThat(validator.violations(order(broken)))
        .hasSize(3)
        .allMatch(violation -> violation.startsWith("GET /api/v1/orders/o-1 200: body /"))
        .anyMatch(violation -> violation.contains("/id"))
        .anyMatch(violation -> violation.contains("/total"))
        .anyMatch(violation -> violation.contains("/placedAt"));
  }

  @Test
  void violations_missingRequiredProperty_isReported() {
    assertThat(validator.violations(order("{\"id\":\"o-1\",\"total\":\"1.00\"}")))
        .singleElement()
        .asString()
        .contains("placedAt");
  }

  @Test
  void violations_bodyIsNotJson_isReported() {
    assertThat(validator.violations(order("{not json")))
        .containsExactly("GET /api/v1/orders/o-1 200: the body is not valid JSON");
  }

  @Test
  void violations_unknownPath_isReported() {
    ObservedResponse unknown =
        response("GET", "/api/v1/menus", 200, "application/json", Map.of(), "{}");

    assertThat(validator.violations(unknown))
        .containsExactly(
            "GET /api/v1/menus 200: no operation in the contract matches GET /api/v1/menus");
  }

  @Test
  void violations_undocumentedMethod_isReported() {
    ObservedResponse put =
        response("PUT", "/api/v1/orders/o-1", 200, "application/json", Map.of(), ORDER);

    assertThat(validator.violations(put)).singleElement().asString().contains("no operation");
  }

  @Test
  void violations_emptyTemplateSegment_doesNotMatch() {
    ObservedResponse empty =
        response("GET", "/api/v1/orders/", 200, "application/json", Map.of(), ORDER);

    assertThat(validator.violations(empty)).singleElement().asString().contains("no operation");
  }

  @Test
  void violations_literalSegment_winsOverTemplateVariable() {
    ObservedResponse export =
        response("GET", "/api/v1/orders/export", 200, "text/csv", Map.of(), "id\no-1\n");

    assertThat(validator.violations(export)).isEmpty();
  }

  @Test
  void violations_statusRange_usesTheRangeResponse() {
    ObservedResponse notFound =
        response(
            "GET",
            "/api/v1/orders/o-9",
            404,
            "application/problem+json",
            Map.of(),
            "{\"status\":404}");

    assertThat(validator.violations(notFound)).isEmpty();
  }

  @Test
  void violations_otherStatus_fallsBackToDefault() {
    ObservedResponse failure =
        response(
            "GET",
            "/api/v1/orders/o-1",
            503,
            "application/problem+json",
            Map.of(),
            "{\"status\":\"x\"}");

    assertThat(validator.violations(failure))
        .singleElement()
        .asString()
        .startsWith("GET /api/v1/orders/o-1 503: body /status");
  }

  @Test
  void violations_undocumentedStatus_isReported() {
    ObservedResponse conflict = response("DELETE", "/api/v1/orders/o-1", 409, null, Map.of(), "");

    assertThat(validator.violations(conflict))
        .containsExactly("DELETE /api/v1/orders/o-1 409: status 409 is not documented");
  }

  @Test
  void violations_requiredHeaderMissing_isReported() {
    ObservedResponse noHeader =
        response("GET", "/api/v1/orders/o-1", 200, "application/json", Map.of(), ORDER);

    assertThat(validator.violations(noHeader))
        .containsExactly("GET /api/v1/orders/o-1 200: required header X-Request-Id is missing");
  }

  @Test
  void violations_headerBreaksItsSchema_isReported() {
    ObservedResponse shortId =
        response(
            "GET",
            "/api/v1/orders/o-1",
            200,
            "application/json",
            Map.of("X-Request-Id", "r"),
            ORDER);

    assertThat(validator.violations(shortId))
        .singleElement()
        .asString()
        .startsWith("GET /api/v1/orders/o-1 200: header X-Request-Id");
  }

  @Test
  void violations_numericHeader_isCheckedAsNumber() {
    ObservedResponse number =
        response("DELETE", "/api/v1/orders/o-1", 204, null, Map.of("X-Retry-After", "30"), "");
    ObservedResponse word =
        response("DELETE", "/api/v1/orders/o-1", 204, null, Map.of("X-Retry-After", "soon"), "");
    ObservedResponse garbage =
        response("DELETE", "/api/v1/orders/o-1", 204, null, Map.of("X-Retry-After", "{"), "");

    assertThat(validator.violations(number)).isEmpty();
    assertThat(validator.violations(word)).singleElement().asString().contains("X-Retry-After");
    assertThat(validator.violations(garbage)).singleElement().asString().contains("X-Retry-After");
  }

  @Test
  void violations_booleanHeader_isCheckedAsBoolean() {
    ObservedResponse yes =
        response("GET", "/api/v1/orders/export", 200, "text/csv", Map.of("X-Partial", "true"), "a");
    ObservedResponse maybe =
        response(
            "GET", "/api/v1/orders/export", 200, "text/csv", Map.of("X-Partial", "maybe"), "a");

    assertThat(validator.violations(yes)).isEmpty();
    assertThat(validator.violations(maybe)).singleElement().asString().contains("X-Partial");
  }

  @Test
  void violations_undeclaredContentType_isReported() {
    ObservedResponse xml =
        response(
            "GET",
            "/api/v1/orders/o-1",
            200,
            "text/xml",
            Map.of("X-Request-Id", "req-1"),
            "<order/>");

    assertThat(validator.violations(xml))
        .containsExactly(
            "GET /api/v1/orders/o-1 200: Content-Type text/xml is not one of [application/json]");
  }

  @Test
  void violations_wildcardMediaRange_acceptsMatchingType() {
    ObservedResponse json =
        response("GET", "/api/v1/orders/export", 200, "application/json", Map.of(), "[1]");

    assertThat(validator.violations(json)).isEmpty();
  }

  @Test
  void violations_missingOrInvalidContentType_isReported() {
    ObservedResponse missing =
        response("GET", "/api/v1/orders/o-1", 200, null, Map.of("X-Request-Id", "req-1"), ORDER);
    ObservedResponse invalid =
        response("GET", "/api/v1/orders/o-1", 200, "json", Map.of("X-Request-Id", "req-1"), ORDER);

    assertThat(validator.violations(missing)).singleElement().asString().contains("not valid");
    assertThat(validator.violations(invalid)).singleElement().asString().contains("not valid");
  }

  @Test
  void violations_declaredBodyMissing_isReported() {
    ObservedResponse get = response("GET", "/api/v1/orders/export", 200, null, Map.of(), "");

    assertThat(validator.violations(get))
        .containsExactly(
            "GET /api/v1/orders/export 200: the contract declares a body, but none was sent");
  }

  @Test
  void violations_bodyWhereNoneIsDeclared_isReported() {
    ObservedResponse deleted =
        response("DELETE", "/api/v1/orders/o-1", 204, "application/json", Map.of(), "{}");

    assertThat(validator.violations(deleted))
        .containsExactly(
            "DELETE /api/v1/orders/o-1 204: the contract declares no body, but one was sent");
  }

  @Test
  void violations_referenceCycle_fails() {
    ObservedResponse loop = response("GET", "/api/v1/loop", 200, null, Map.of(), "");

    assertThatThrownBy(() -> validator.violations(loop))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("too long");
  }

  @Test
  void violations_externalReference_isRefused() {
    ObservedResponse far = response("GET", "/api/v1/far", 200, null, Map.of(), "");

    assertThatThrownBy(() -> validator.violations(far))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Only local references");
  }

  @Test
  void forDocument_notOpenApi31_isRefused() {
    assertThatThrownBy(() -> OpenApiResponseValidator.forDocument("{\"openapi\":\"3.0.3\"}"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void committedContract_isReadOnceAndShared() {
    assertThat(OpenApiResponseValidator.committedContract())
        .isSameAs(OpenApiResponseValidator.committedContract());
  }
}
