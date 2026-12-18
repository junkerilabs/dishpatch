package dev.manish.dishpatch.shared.api;

import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.error.Problems;
import dev.manish.dishpatch.shared.web.RequestBodyTooLargeException;
import dev.manish.dishpatch.shared.web.RequestIdFilter;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.stereotype.Component;

/**
 * Gives every operation the error responses it can return, as shared components with examples, so a
 * controller declares only its own outcomes and the UI can mock every error from the contract.
 *
 * <p>Each operation gets 400 and 403, 404 when its path has a variable, 413 and 415 when it takes a
 * body, and a {@code default} response for anything else. A response the operation declares itself
 * is kept. Every response also documents the {@value RequestIdFilter#HEADER} header.
 */
@Component
public class StandardResponsesOpenApiCustomizer implements OpenApiCustomizer {

  /** Shared response for a malformed or invalid request. */
  static final String BAD_REQUEST = "BadRequest";

  /** Shared response for a refused request. */
  static final String FORBIDDEN = "Forbidden";

  /** Shared response for a missing resource. */
  static final String NOT_FOUND = "NotFound";

  /** Shared response for a body over the size limit. */
  static final String CONTENT_TOO_LARGE = "ContentTooLarge";

  /** Shared response for a body in a format the endpoint does not read. */
  static final String UNSUPPORTED_MEDIA_TYPE = "UnsupportedMediaType";

  /** Shared response for every other error. */
  static final String UNEXPECTED_ERROR = "UnexpectedError";

  private static final String RESPONSES_REF = "#/components/responses/";
  private static final String HEADERS_REF = "#/components/headers/";
  private static final String PROBLEM_REF =
      "#/components/schemas/" + ErrorCatalogOpenApiCustomizer.SCHEMA_NAME;
  private static final String PROBLEM_JSON =
      org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON_VALUE;

  /** Path used in every example's {@code instance}. */
  private static final String EXAMPLE_PATH = "/api/v1/orders";

  /** Request id used in every example. */
  private static final String EXAMPLE_REQUEST_ID = "0b5c6d2e-4f7a-4c1b-9e3d-8a2f1c7b6e90";

  /** Body limit used in the 413 example, the application's default. */
  private static final long EXAMPLE_BODY_LIMIT = 102_400;

  @Override
  public void customise(OpenAPI openApi) {
    Components components = openApi.getComponents();
    if (components == null) {
      components = new Components();
      openApi.setComponents(components);
    }
    components.addHeaders(
        RequestIdFilter.HEADER,
        new Header()
            .description(
                "Correlation id of the request: the caller's own if it sent a valid one,"
                    + " otherwise a new one. Quote it when reporting a problem.")
            .required(true)
            .schema(new StringSchema()));
    standardResponses().forEach(components::addResponses);

    if (openApi.getPaths() != null) {
      openApi
          .getPaths()
          .forEach(
              (path, item) -> item.readOperations().forEach(op -> completeResponses(path, op)));
    }
  }

  /**
   * Adds the shared error responses an operation can return and the request id header.
   *
   * @param path the operation's path template
   * @param operation the operation
   */
  private static void completeResponses(String path, Operation operation) {
    ApiResponses responses = operation.getResponses();
    if (responses == null) {
      responses = new ApiResponses();
      operation.setResponses(responses);
    }
    responses.values().forEach(StandardResponsesOpenApiCustomizer::addRequestIdHeader);
    responses.putIfAbsent("400", reference(BAD_REQUEST));
    responses.putIfAbsent("403", reference(FORBIDDEN));
    if (path.contains("{")) {
      responses.putIfAbsent("404", reference(NOT_FOUND));
    }
    if (operation.getRequestBody() != null) {
      responses.putIfAbsent("413", reference(CONTENT_TOO_LARGE));
      responses.putIfAbsent("415", reference(UNSUPPORTED_MEDIA_TYPE));
    }
    responses.putIfAbsent("default", reference(UNEXPECTED_ERROR));
  }

  /**
   * Documents the request id header on a response the operation declares itself.
   *
   * @param response the response; a reference to a shared response already has the header
   */
  private static void addRequestIdHeader(ApiResponse response) {
    if (response.get$ref() != null) {
      return;
    }
    if (response.getHeaders() == null
        || !response.getHeaders().containsKey(RequestIdFilter.HEADER)) {
      response.addHeaderObject(
          RequestIdFilter.HEADER, new Header().$ref(HEADERS_REF + RequestIdFilter.HEADER));
    }
  }

  /**
   * A reference to a shared response.
   *
   * @param name the response's name under components
   * @return the reference
   */
  private static ApiResponse reference(String name) {
    return new ApiResponse().$ref(RESPONSES_REF + name);
  }

  /**
   * The shared error responses, each with examples a client can mock.
   *
   * @return the responses by name
   */
  static Map<String, ApiResponse> standardResponses() {
    Map<String, ApiResponse> responses = new LinkedHashMap<>();
    responses.put(
        BAD_REQUEST,
        problemResponse(
            "The request is malformed or has invalid values.",
            Map.of(
                "validationFailed",
                example(
                    PlatformErrorCode.VALIDATION_FAILED,
                    GlobalExceptionHandler.VALIDATION_DETAIL,
                    List.of(
                        Map.of(
                            "field",
                            "lines[0].quantity",
                            "code",
                            "Min",
                            "message",
                            "must be greater than or equal to 1"))),
                "malformedRequest",
                example(PlatformErrorCode.MALFORMED_REQUEST, "Failed to read request", null))));
    responses.put(
        FORBIDDEN,
        problemResponse(
            "The caller may not perform this request, or a cookie-authenticated request lacks"
                + " its CSRF token.",
            Map.of(
                "accessDenied",
                example(
                    PlatformErrorCode.ACCESS_DENIED,
                    "You are not allowed to perform this request.",
                    null),
                "csrfTokenInvalid",
                example(
                    PlatformErrorCode.CSRF_TOKEN_INVALID,
                    "The request needs a valid CSRF token.",
                    null))));
    responses.put(
        NOT_FOUND,
        problemResponse(
            "Nothing exists at this path, or the caller may not know that it does.",
            Map.of(
                "notFound",
                example(
                    PlatformErrorCode.NOT_FOUND, GlobalExceptionHandler.NOT_FOUND_DETAIL, null))));
    responses.put(
        CONTENT_TOO_LARGE,
        problemResponse(
            "The request body is larger than this endpoint accepts.",
            Map.of(
                "payloadTooLarge",
                example(
                    PlatformErrorCode.PAYLOAD_TOO_LARGE,
                    RequestBodyTooLargeException.detail(EXAMPLE_BODY_LIMIT),
                    null))));
    responses.put(
        UNSUPPORTED_MEDIA_TYPE,
        problemResponse(
            "The request body is not in a format this endpoint reads.",
            Map.of(
                "unsupportedMediaType",
                example(
                    PlatformErrorCode.UNSUPPORTED_MEDIA_TYPE,
                    "Content-Type 'text/plain' is not supported.",
                    null))));
    responses.put(
        UNEXPECTED_ERROR,
        problemResponse(
            "Any other error, such as an unexpected failure or a dependency that is down.",
            Map.of(
                "internalError",
                example(PlatformErrorCode.INTERNAL_ERROR, Problems.GENERIC_DETAIL, null),
                "serviceUnavailable",
                example(
                    PlatformErrorCode.SERVICE_UNAVAILABLE,
                    GlobalExceptionHandler.UNAVAILABLE_DETAIL,
                    null))));
    return responses;
  }

  /**
   * A problem response with named examples.
   *
   * @param description when the response is sent
   * @param examples the examples by name
   * @return the response
   */
  private static ApiResponse problemResponse(String description, Map<String, Example> examples) {
    MediaType media = new MediaType().schema(new Schema<>().$ref(PROBLEM_REF));
    examples.forEach(media::addExamples);
    return new ApiResponse()
        .description(description)
        .content(new Content().addMediaType(PROBLEM_JSON, media))
        .addHeaderObject(
            RequestIdFilter.HEADER, new Header().$ref(HEADERS_REF + RequestIdFilter.HEADER));
  }

  /**
   * An example problem as the application sends it.
   *
   * @param code the error code
   * @param detail the explanation
   * @param errors the rejected values of a validation problem, or null
   * @return the example
   */
  private static Example example(
      ErrorCode code, String detail, @Nullable List<Map<String, String>> errors) {
    Map<String, Object> problem = new LinkedHashMap<>();
    problem.put("type", code.type().toString());
    problem.put("title", code.title());
    problem.put("status", code.status().value());
    problem.put("detail", detail);
    problem.put("instance", EXAMPLE_PATH);
    problem.put(Problems.CODE, code.name());
    problem.put(Problems.REQUEST_ID, EXAMPLE_REQUEST_ID);
    if (errors != null) {
      problem.put(Problems.ERRORS, errors);
    }
    return new Example().summary(code.title()).value(problem);
  }
}
