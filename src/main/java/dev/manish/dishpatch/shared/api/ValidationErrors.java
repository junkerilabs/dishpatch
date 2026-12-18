package dev.manish.dishpatch.shared.api;

import dev.manish.dishpatch.shared.error.FieldViolation;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.TypeMismatchException;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.core.MethodParameter;
import org.springframework.util.StringUtils;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.validation.method.MethodValidationResult;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Turns Spring's validation results into the {@code errors} list of a validation problem.
 *
 * <p>Each entry names the field as the client sent it ({@code lines[0].quantity}, or the query,
 * path or header parameter name), the failed rule as the constraint's simple name, and the
 * constraint's message. Rejected values are never repeated, because they may be personal data.
 */
final class ValidationErrors {

  /** Code for a value that cannot be converted to the parameter's type. */
  static final String TYPE_MISMATCH = "TypeMismatch";

  /** Code for a required parameter that is missing, the same as for a missing body field. */
  static final String MISSING = "NotNull";

  /** Message for a required parameter that is missing. */
  static final String MISSING_MESSAGE = "is required";

  /** Code used when Spring gives no code at all. */
  private static final String UNKNOWN_CODE = "Invalid";

  /** Message used when a rule has no message. */
  private static final String UNKNOWN_MESSAGE = "is invalid";

  private ValidationErrors() {}

  /**
   * The violations of a validated request body or bound object.
   *
   * @param result the binding result
   * @return the violations in a stable order
   */
  static List<FieldViolation> of(BindingResult result) {
    List<FieldViolation> violations = new ArrayList<>();
    addErrors("", result.getFieldErrors(), result.getGlobalErrors(), violations);
    return sorted(violations);
  }

  /**
   * The violations found by method validation of a controller's parameters.
   *
   * @param result the method validation result
   * @return the violations in a stable order
   */
  static List<FieldViolation> of(MethodValidationResult result) {
    List<FieldViolation> violations = new ArrayList<>();
    for (ParameterValidationResult parameter : result.getParameterValidationResults()) {
      boolean bean = parameter instanceof ParameterErrors;
      String path =
          parameterName(parameter.getMethodParameter(), bean) + containerSuffix(parameter);
      if (parameter instanceof ParameterErrors errors) {
        addErrors(path, errors.getFieldErrors(), errors.getGlobalErrors(), violations);
      } else {
        for (MessageSourceResolvable error : parameter.getResolvableErrors()) {
          violations.add(violation(emptyToNull(path), error));
        }
      }
    }
    for (MessageSourceResolvable error : result.getCrossParameterValidationResults()) {
      violations.add(violation(null, error));
    }
    return sorted(violations);
  }

  /**
   * The violation for a parameter whose value has the wrong type.
   *
   * @param name the parameter name
   * @param exception the conversion failure
   * @return the violation
   */
  static FieldViolation typeMismatch(String name, TypeMismatchException exception) {
    return new FieldViolation(name, TYPE_MISMATCH, typeMessage(exception.getRequiredType()));
  }

  /**
   * The violation for a missing required parameter.
   *
   * @param name the parameter name
   * @return the violation
   */
  static FieldViolation missing(String name) {
    return new FieldViolation(name, MISSING, MISSING_MESSAGE);
  }

  /**
   * Adds the field and object errors of one bound object.
   *
   * @param path where the object is, empty for the request body itself
   * @param fieldErrors errors on the object's fields
   * @param globalErrors errors on the object as a whole
   * @param violations the list to add to
   */
  private static void addErrors(
      String path,
      List<FieldError> fieldErrors,
      List<ObjectError> globalErrors,
      List<FieldViolation> violations) {
    for (FieldError error : fieldErrors) {
      String field = join(path, error.getField());
      if (error.isBindingFailure()) {
        violations.add(new FieldViolation(field, TYPE_MISMATCH, typeMessage(null)));
      } else {
        violations.add(violation(field, error));
      }
    }
    for (ObjectError error : globalErrors) {
      violations.add(violation(emptyToNull(path), error));
    }
  }

  /**
   * Builds one violation from a Spring error.
   *
   * @param field the field path, or {@code null} for the whole request
   * @param error the error
   * @return the violation
   */
  private static FieldViolation violation(@Nullable String field, MessageSourceResolvable error) {
    String message = error.getDefaultMessage();
    return new FieldViolation(
        field, code(error), StringUtils.hasText(message) ? message : UNKNOWN_MESSAGE);
  }

  /**
   * The constraint's simple name. Spring lists the codes from most to least specific, and the last
   * one is the bare constraint name, such as {@code NotBlank}.
   *
   * @param error the error
   * @return the code
   */
  private static String code(MessageSourceResolvable error) {
    String[] codes = error.getCodes();
    if (codes == null || codes.length == 0) {
      return UNKNOWN_CODE;
    }
    String code = codes[codes.length - 1];
    if (!StringUtils.hasText(code)) {
      return UNKNOWN_CODE;
    }
    return TypeMismatchException.ERROR_CODE.equals(code) ? TYPE_MISMATCH : code;
  }

  /**
   * The name the client uses for a controller parameter: the request parameter, path variable or
   * header name. A request body, or an object bound from several query parameters, has no name of
   * its own, so its fields are reported at the top level.
   *
   * @param parameter the controller method parameter
   * @param bean whether the parameter is an object validated field by field
   * @return the name, empty for a body or bound object
   */
  private static String parameterName(MethodParameter parameter, boolean bean) {
    String name = annotatedName(parameter);
    if (name != null) {
      return name.isEmpty() ? javaName(parameter) : name;
    }
    if (bean || parameter.hasParameterAnnotation(RequestBody.class)) {
      return "";
    }
    return javaName(parameter);
  }

  /**
   * The name given on the parameter's binding annotation.
   *
   * @param parameter the controller method parameter
   * @return the given name, empty if the annotation names none, or {@code null} without one
   */
  private static @Nullable String annotatedName(MethodParameter parameter) {
    RequestParam requestParam = parameter.getParameterAnnotation(RequestParam.class);
    if (requestParam != null) {
      return firstNonEmpty(requestParam.name(), requestParam.value());
    }
    PathVariable pathVariable = parameter.getParameterAnnotation(PathVariable.class);
    if (pathVariable != null) {
      return firstNonEmpty(pathVariable.name(), pathVariable.value());
    }
    RequestHeader requestHeader = parameter.getParameterAnnotation(RequestHeader.class);
    return requestHeader == null
        ? null
        : firstNonEmpty(requestHeader.name(), requestHeader.value());
  }

  /**
   * The first of an annotation's two aliased attributes that is set.
   *
   * @param name the {@code name} attribute
   * @param value the {@code value} attribute
   * @return whichever is set, or empty if neither is
   */
  private static String firstNonEmpty(String name, String value) {
    return name.isEmpty() ? value : name;
  }

  /**
   * The parameter's name in the Java source, which Spring uses when the annotation names none.
   *
   * @param parameter the controller method parameter
   * @return the name, empty if the compiler did not keep it
   */
  private static String javaName(MethodParameter parameter) {
    String name = parameter.getParameterName();
    return name == null ? "" : name;
  }

  /**
   * The index or key of a list or map element, such as {@code [2]}.
   *
   * @param parameter the validation result of one element
   * @return the suffix, empty when the result is not for an element
   */
  private static String containerSuffix(ParameterValidationResult parameter) {
    if (parameter.getContainerIndex() != null) {
      return "[" + parameter.getContainerIndex() + "]";
    }
    if (parameter.getContainerKey() != null) {
      return "[" + parameter.getContainerKey() + "]";
    }
    return "";
  }

  /**
   * Joins an object's path and a field path inside it.
   *
   * @param path the object's path, possibly empty
   * @param field the field path, possibly empty or starting with an index
   * @return the joined path
   */
  private static String join(String path, String field) {
    if (path.isEmpty()) {
      return field;
    }
    if (field.isEmpty() || field.startsWith("[")) {
      return path + field;
    }
    return path + "." + field;
  }

  /**
   * Reports an empty path as no field.
   *
   * @param path the path
   * @return the path, or {@code null} if it is empty
   */
  private static @Nullable String emptyToNull(String path) {
    return path.isEmpty() ? null : path;
  }

  /**
   * Explains the expected format without repeating the rejected value.
   *
   * @param type the expected type, if known
   * @return the message
   */
  private static String typeMessage(@Nullable Class<?> type) {
    if (type == null) {
      return "has an invalid format";
    }
    if (Number.class.isAssignableFrom(type)
        || (type.isPrimitive() && type != boolean.class && type != char.class)) {
      return "must be a number";
    }
    if (type == Boolean.class || type == boolean.class) {
      return "must be true or false";
    }
    if (type.isEnum()) {
      return "must be one of " + Arrays.toString(type.getEnumConstants());
    }
    if (type == UUID.class) {
      return "must be a UUID";
    }
    if (Temporal.class.isAssignableFrom(type)) {
      return "must be an ISO-8601 date or time";
    }
    return "has an invalid format";
  }

  /**
   * Sorts violations so the response is the same for the same request.
   *
   * @param violations the violations
   * @return a sorted, unmodifiable copy
   */
  private static List<FieldViolation> sorted(List<FieldViolation> violations) {
    return violations.stream().sorted(FieldViolation.ORDER).toList();
  }
}
