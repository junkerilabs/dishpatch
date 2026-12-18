package dev.manish.dishpatch.shared.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.error.FieldViolation;
import java.lang.reflect.Method;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.TypeMismatchException;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.MethodParameter;
import org.springframework.validation.FieldError;
import org.springframework.validation.MapBindingResult;
import org.springframework.validation.ObjectError;
import org.springframework.validation.method.MethodValidationResult;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

class ValidationErrorsTest {

  private static final Method SAMPLE = sampleMethod();

  @Test
  void bindingResult_bindingFailureAndObjectError_areReportedWithoutTheValue() {
    MapBindingResult result = new MapBindingResult(new HashMap<>(), "item");
    result.addError(
        new FieldError(
            "item",
            "price",
            "secret-value",
            true,
            new String[] {"typeMismatch.item.price", "typeMismatch"},
            null,
            "Failed to convert secret-value"));
    result.addError(new ObjectError("item", new String[] {"TimeRange"}, null, "must be after"));
    result.addError(new ObjectError("item", null, null, null));

    List<FieldViolation> violations = ValidationErrors.of(result);

    assertThat(violations)
        .containsExactly(
            new FieldViolation(null, "Invalid", "is invalid"),
            new FieldViolation(null, "TimeRange", "must be after"),
            new FieldViolation("price", "TypeMismatch", "has an invalid format"));
  }

  @Test
  void methodValidation_namesEachParameterAsTheClientSentIt() {
    MethodValidationResult result =
        MethodValidationResult.create(
            this,
            SAMPLE,
            List.of(
                simple(0, error("Min", "must be at least 1")),
                simple(1, error("Size", "is too long")),
                simple(2, error("Slug", "is not a slug")),
                simple(3, error("Slug", "is not a slug")),
                simple(5, error("NotBlank", "must not be blank"))),
            List.of(error("ScriptAssert", "dates do not match")));

    assertThat(ValidationErrors.of(result))
        .extracting(FieldViolation::field)
        .containsExactly(null, "X-Store", "id", "plain", "q", "size");
  }

  @Test
  void methodValidation_bodyMapElements_areReportedByKey() {
    MapBindingResult errors = new MapBindingResult(new HashMap<>(), "option");
    errors.addError(
        new FieldError(
            "option", "label", "", false, new String[] {"NotBlank"}, null, "must not be blank"));
    errors.addError(new ObjectError("option", new String[] {"TimeRange"}, null, "bad range"));
    ParameterErrors element =
        new ParameterErrors(parameter(4), "large", errors, Map.of(), null, "large");

    List<FieldViolation> violations =
        ValidationErrors.of(MethodValidationResult.create(this, SAMPLE, List.of(element)));

    assertThat(violations)
        .containsExactly(
            new FieldViolation("[large]", "TimeRange", "bad range"),
            new FieldViolation("[large].label", "NotBlank", "must not be blank"));
  }

  @Test
  void methodValidation_errorWithoutCodeOrMessage_getsGenericOnes() {
    MethodValidationResult result =
        MethodValidationResult.create(
            this, SAMPLE, List.of(simple(0, new DefaultMessageSourceResolvable((String) null))));

    assertThat(ValidationErrors.of(result))
        .containsExactly(new FieldViolation("size", "Invalid", "is invalid"));
  }

  static Stream<Arguments> typeMessages() {
    return Stream.of(
        Arguments.of(int.class, "must be a number"),
        Arguments.of(Long.class, "must be a number"),
        Arguments.of(boolean.class, "must be true or false"),
        Arguments.of(Boolean.class, "must be true or false"),
        Arguments.of(TimeUnit.class, "must be one of " + List.of(TimeUnit.values())),
        Arguments.of(UUID.class, "must be a UUID"),
        Arguments.of(LocalDate.class, "must be an ISO-8601 date or time"),
        Arguments.of(char.class, "has an invalid format"),
        Arguments.of(String.class, "has an invalid format"));
  }

  @ParameterizedTest
  @MethodSource("typeMessages")
  void typeMismatch_explainsTheExpectedFormat(Class<?> type, String message) {
    FieldViolation violation =
        ValidationErrors.typeMismatch("value", new TypeMismatchException("x", type));

    assertThat(violation).isEqualTo(new FieldViolation("value", "TypeMismatch", message));
  }

  @Test
  void missing_isReportedAsNotNull() {
    assertThat(ValidationErrors.missing("page_size"))
        .isEqualTo(new FieldViolation("page_size", "NotNull", "is required"));
  }

  private static ParameterValidationResult simple(int index, MessageSourceResolvable error) {
    return new ParameterValidationResult(
        parameter(index), "value", List.of(error), null, null, null, (e, type) -> null);
  }

  private static MessageSourceResolvable error(String code, String message) {
    return new DefaultMessageSourceResolvable(new String[] {code + ".sample", code}, message);
  }

  private static MethodParameter parameter(int index) {
    MethodParameter parameter = new MethodParameter(SAMPLE, index);
    parameter.initParameterNameDiscovery(new DefaultParameterNameDiscoverer());
    return parameter;
  }

  private static Method sampleMethod() {
    try {
      return Sample.class.getDeclaredMethod(
          "handle", int.class, String.class, String.class, String.class, Map.class, String.class);
    } catch (NoSuchMethodException e) {
      throw new IllegalStateException(e);
    }
  }

  interface Sample {
    void handle(
        @RequestParam int size,
        @RequestParam(value = "q") String query,
        @RequestHeader(name = "X-Store") String store,
        @PathVariable String id,
        @RequestBody Map<String, Object> options,
        String plain);
  }
}
