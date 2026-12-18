package dev.manish.dishpatch.shared.error;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Comparator;
import org.jspecify.annotations.Nullable;

/**
 * One rejected request value, as listed in the {@code errors} member of a validation problem.
 *
 * @param field where the value is, as a JSON-style path such as {@code lines[0].quantity}, or a
 *     query, path or header parameter name; {@code null} when the rule covers the whole request
 * @param code the rule that failed, such as {@code NotBlank}, {@code Size} or {@code Slug}
 * @param message what is wrong, without repeating the rejected value
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record FieldViolation(@Nullable String field, String code, String message) {

  /** Orders violations by field, then code, so a response lists them the same way every time. */
  public static final Comparator<FieldViolation> ORDER =
      Comparator.comparing(
              FieldViolation::field, Comparator.nullsFirst(Comparator.<String>naturalOrder()))
          .thenComparing(FieldViolation::code)
          .thenComparing(FieldViolation::message);
}
