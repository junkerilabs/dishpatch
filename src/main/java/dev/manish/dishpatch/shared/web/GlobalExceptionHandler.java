package dev.manish.dishpatch.shared.web;

import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.logging.LogFields;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.lang.annotation.Annotation;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.core.MethodParameter;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.annotation.MergedAnnotation;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.MatrixVariable;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.databind.exc.InvalidFormatException;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.exc.PropertyBindingException;

/**
 * Turns every exception that leaves a controller into an RFC 9457 problem document.
 *
 * <p>Spring's {@link ResponseEntityExceptionHandler} already maps the framework's own exceptions
 * (404 no handler, 405, 406, 415, 400 binding and conversion) and every {@link
 * org.springframework.web.ErrorResponse}, which includes {@link
 * dev.manish.dishpatch.shared.error.DomainException} and {@code ResponseStatusException}. This
 * class only adds the members ADR 0012 requires on every problem ({@code code}, a {@code type} from
 * the code, and {@code requestId}) and the generic 500 for anything unexpected.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

  /** Problem property that carries the correlation id of the request. */
  public static final String REQUEST_ID = "requestId";

  /** Problem property that lists the invalid values of a validation problem. */
  static final String ERRORS = "errors";

  private static final Logger LOG = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  /**
   * Annotations that bind a request value under a public name that can differ from the Java name.
   */
  private static final List<Class<? extends Annotation>> NAMED_VALUES =
      List.of(
          RequestParam.class,
          PathVariable.class,
          RequestHeader.class,
          CookieValue.class,
          MatrixVariable.class);

  /**
   * Hands authentication and authorization failures back to Spring Security, which answers 401 for
   * a caller without a valid token and 403 for one without the role. Without this, a refusal by
   * {@code @PreAuthorize} would reach {@link #handleUnexpected} and become a 500.
   *
   * @param exception the refusal from method security or the security context
   * @throws Exception always, the same exception
   */
  @ExceptionHandler({AccessDeniedException.class, AuthenticationException.class})
  void rethrowSecurityFailure(Exception exception) throws Exception {
    throw exception;
  }

  /**
   * Answers an optimistic lock failure with a 409: another request saved the same row between this
   * request reading it and saving it, so the change was not applied and the caller reads again.
   *
   * @param exception the failure Hibernate raised at the version check
   * @param request the current request
   * @return the 409 problem response
   */
  @ExceptionHandler(OptimisticLockingFailureException.class)
  ResponseEntity<Object> handleStaleVersion(
      OptimisticLockingFailureException exception, WebRequest request) {
    PlatformErrorCode code = PlatformErrorCode.STALE_VERSION;
    return handleExceptionInternal(
        exception,
        code.toProblem("Another request changed this resource at the same time. Read it again."),
        new HttpHeaders(),
        code.status(),
        request);
  }

  /**
   * Answers any exception nothing else handles with a generic 500. The exception and its stack
   * trace go to the log; the response carries only the correlation id.
   *
   * @param exception the unexpected exception
   * @param request the current request
   * @return the 500 problem response
   */
  @ExceptionHandler(Exception.class)
  // Springdoc copies the responses of this advice into every operation. "default" documents that
  // any status an operation does not list (400, 401, 403, 404, 422 ...) is a problem document.
  @ApiResponse(
      responseCode = "default",
      description = "Any other error, as a problem document. The code member names the error.",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @ApiResponse(
      responseCode = "500",
      description = "Unexpected server error. Quote the requestId when reporting it.",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  ResponseEntity<Object> handleUnexpected(Exception exception, WebRequest request) {
    LOG.error("Unexpected error", exception);
    PlatformErrorCode code = PlatformErrorCode.INTERNAL_ERROR;
    return handleExceptionInternal(
        exception,
        code.toProblem(
            "The request could not be completed. Quote the requestId when reporting it."),
        new HttpHeaders(),
        code.status(),
        request);
  }

  /**
   * Answers a JSON body over Jackson's document length limit ({@code
   * spring.jackson.factory.constraints.read.max-document-length}) with a 413; any other body that
   * cannot be read keeps Spring's 400, with the field named when one value was the cause, such as a
   * name that is not on an enum's list.
   *
   * @param exception the read failure
   * @param headers headers for the response
   * @param status the status Spring chose (400)
   * @param request the current request
   * @return the 413 problem response, or Spring's 400 for any other unreadable body
   */
  @Override
  protected ResponseEntity<Object> handleHttpMessageNotReadable(
      HttpMessageNotReadableException exception,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    if (isOverDocumentLength(exception)) {
      PlatformErrorCode code = PlatformErrorCode.PAYLOAD_TOO_LARGE;
      return handleExceptionInternal(
          exception,
          code.toProblem("The request body is larger than this endpoint accepts."),
          headers,
          code.status(),
          request);
    }
    if (exception.getCause() instanceof MismatchedInputException misfit
        && !misfit.getPath().isEmpty()) {
      ProblemDetail problem =
          PlatformErrorCode.MALFORMED_REQUEST.toProblem("The request body could not be read.");
      problem.setProperty(ERRORS, List.of(InvalidValue.unreadable(misfit)));
      return handleExceptionInternal(exception, problem, headers, status, request);
    }
    return super.handleHttpMessageNotReadable(exception, headers, status, request);
  }

  /**
   * Whether Jackson stopped reading because the document is over its length limit. Jackson uses one
   * exception type for every read constraint (also nesting depth, number and name length), and only
   * the message names which one, so the message is checked; {@code RequestSizeLimitsTest} fails if
   * a Jackson upgrade changes it.
   *
   * @param exception the read failure
   * @return {@code true} for the document length limit only
   */
  private static boolean isOverDocumentLength(HttpMessageNotReadableException exception) {
    return NestedExceptionUtils.getMostSpecificCause(exception)
            instanceof StreamConstraintsException constraint
        && Objects.requireNonNullElse(constraint.getMessage(), "").startsWith("Document length");
  }

  /**
   * Answers a request body that failed Bean Validation with a 400 that lists each invalid field.
   *
   * @param exception the binding failure
   * @param headers headers for the response
   * @param status the status Spring chose (400)
   * @param request the current request
   * @return the 400 problem response
   */
  @Override
  protected ResponseEntity<Object> handleMethodArgumentNotValid(
      MethodArgumentNotValidException exception,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    List<InvalidValue> errors =
        exception.getBindingResult().getAllErrors().stream().map(InvalidValue::of).toList();
    return handleExceptionInternal(exception, validationProblem(errors), headers, status, request);
  }

  /**
   * Answers path, query and header parameters (and bodies checked by method validation) that failed
   * validation with a 400 that lists each invalid value. A controller's own return value that fails
   * its constraints is a server fault, so it gets the generic 500 instead.
   *
   * @param exception the method validation failure
   * @param headers headers for the response
   * @param status the status Spring chose (400 for parameters, 500 for a return value)
   * @param request the current request
   * @return the 400 problem response, or the generic 500 for a return value
   */
  @Override
  protected ResponseEntity<Object> handleHandlerMethodValidationException(
      HandlerMethodValidationException exception,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    if (exception.isForReturnValue()) {
      return handleUnexpected(exception, request);
    }
    List<InvalidValue> errors = new ArrayList<>();
    for (ParameterValidationResult result : exception.getParameterValidationResults()) {
      if (result instanceof ParameterErrors bound) {
        bound.getAllErrors().forEach(error -> errors.add(InvalidValue.of(error)));
      } else {
        String parameter = publicName(result.getMethodParameter());
        result
            .getResolvableErrors()
            .forEach(error -> errors.add(InvalidValue.of(parameter, error)));
      }
    }
    return handleExceptionInternal(exception, validationProblem(errors), headers, status, request);
  }

  /**
   * The name the client used for a parameter: the name given on its binding annotation, such as
   * {@code @RequestParam("page_size")}, or else its Java name.
   *
   * @param parameter the controller method parameter
   * @return the public name of the parameter
   */
  static String publicName(MethodParameter parameter) {
    MergedAnnotations annotations = MergedAnnotations.from(parameter.getParameter());
    for (Class<? extends Annotation> type : NAMED_VALUES) {
      MergedAnnotation<? extends Annotation> binding = annotations.get(type);
      if (binding.isPresent() && !binding.getString("name").isEmpty()) {
        return binding.getString("name");
      }
    }
    return Objects.requireNonNullElse(parameter.getParameterName(), "");
  }

  /**
   * The 400 problem for a validation failure.
   *
   * @param errors each invalid value
   * @return the {@code VALIDATION_FAILED} problem with its {@code errors} list
   */
  private static ProblemDetail validationProblem(List<InvalidValue> errors) {
    ProblemDetail problem =
        PlatformErrorCode.VALIDATION_FAILED.toProblem("One or more values are invalid.");
    problem.setProperty(ERRORS, errors);
    return problem;
  }

  /**
   * One invalid value in a validation problem's {@code errors} list.
   *
   * @param field the path of the value, such as {@code items[0].name}, or the parameter name
   * @param code the constraint that failed, such as {@code NotBlank} or {@code Size}
   * @param message what the value must be, for people to read
   */
  public record InvalidValue(String field, String code, String message) {

    /**
     * The entry for a binding error, named by its property path.
     *
     * @param error a field or object error from a bound request body
     * @return the entry
     */
    static InvalidValue of(MessageSourceResolvable error) {
      String field = error instanceof FieldError fieldError ? fieldError.getField() : "";
      return of(field, error);
    }

    /**
     * The entry for an error on a named value; the code is the constraint's simple name, the last
     * and least specific of the error's message codes.
     *
     * @param field the property path or parameter name
     * @param error the validation error
     * @return the entry
     */
    static InvalidValue of(String field, MessageSourceResolvable error) {
      String[] codes = error.getCodes();
      String code = codes == null || codes.length == 0 ? "Invalid" : codes[codes.length - 1];
      return new InvalidValue(field, code, error.getDefaultMessage()); // skipcq: JAVA-W1035
    }

    /**
     * The entry for a value in a JSON body that does not fit its field.
     *
     * @param misfit the read failure, whose path is not empty
     * @return the entry; for an enum, the message lists the names it takes
     */
    static InvalidValue unreadable(MismatchedInputException misfit) {
      StringBuilder field = new StringBuilder();
      for (JacksonException.Reference step : misfit.getPath()) {
        if (step.getPropertyName() == null) {
          field.append('[').append(step.getIndex()).append(']');
        } else {
          field.append(field.isEmpty() ? "" : ".").append(step.getPropertyName());
        }
      }
      return new InvalidValue(field.toString(), "Unreadable", expected(misfit));
    }

    private static String expected(MismatchedInputException misfit) {
      if (misfit instanceof PropertyBindingException) {
        return "is not a field of this request";
      }
      Class<?> type = misfit.getTargetType();
      if (misfit instanceof InvalidFormatException && type != null && type.isEnum()) {
        return "must be one of %s"
            .formatted(
                Arrays.stream(type.getEnumConstants())
                    .map(name -> ((Enum<?>) name).name())
                    .collect(Collectors.joining(", ")));
      }
      return "is not a value this field takes";
    }
  }

  @Override
  protected ResponseEntity<Object> handleExceptionInternal(
      Exception exception,
      Object body,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    ResponseEntity<Object> response =
        super.handleExceptionInternal(exception, body, headers, status, request);
    if (response != null && response.getBody() instanceof ProblemDetail problem) {
      completeProblem(problem, response.getStatusCode(), request);
    }
    return response;
  }

  /**
   * Adds the members every problem carries: the code, the path as {@code instance} and the request
   * id. A framework problem has no code yet, so it gets the platform code for its status, with that
   * code's type and title.
   */
  private static void completeProblem(
      ProblemDetail problem, HttpStatusCode status, WebRequest request) {
    if (problem.getProperties() == null
        || !problem.getProperties().containsKey(ErrorCode.PROPERTY)) {
      PlatformErrorCode code = PlatformErrorCode.forStatus(status);
      ProblemDetail coded = code.toProblem(problem.getDetail());
      problem.setType(coded.getType());
      problem.setTitle(coded.getTitle());
      problem.setProperty(ErrorCode.PROPERTY, code.name());
    }
    if (problem.getInstance() == null && request instanceof ServletWebRequest servletRequest) {
      problem.setInstance(URI.create(servletRequest.getRequest().getRequestURI()));
    }
    String requestId = MDC.get(LogFields.REQUEST_ID);
    if (requestId != null) {
      problem.setProperty(REQUEST_ID, requestId);
    }
  }
}
