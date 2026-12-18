package dev.manish.dishpatch.shared.validation;

import static java.lang.annotation.ElementType.ANNOTATION_TYPE;
import static java.lang.annotation.ElementType.FIELD;
import static java.lang.annotation.ElementType.METHOD;
import static java.lang.annotation.ElementType.PARAMETER;
import static java.lang.annotation.ElementType.TYPE_USE;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A URL-safe identifier such as {@code spicy-noodles-2}: lowercase letters and digits in groups
 * joined by single hyphens, at most {@value SlugValidator#MAX_LENGTH} characters. {@code null} is
 * valid; add {@code @NotNull} when the value is required.
 */
@BoundedLength
@Documented
@Constraint(validatedBy = SlugValidator.class)
@Target({FIELD, METHOD, PARAMETER, ANNOTATION_TYPE, TYPE_USE})
@Retention(RetentionPolicy.RUNTIME)
public @interface Slug {

  /**
   * The message returned to the caller.
   *
   * @return the message
   */
  String message() default
      "must be lowercase letters and digits joined by single hyphens, at most 64 characters";

  /**
   * The validation groups the constraint belongs to.
   *
   * @return the groups
   */
  Class<?>[] groups() default {};

  /**
   * Extra data for the validation client.
   *
   * @return the payload
   */
  Class<? extends Payload>[] payload() default {};
}
