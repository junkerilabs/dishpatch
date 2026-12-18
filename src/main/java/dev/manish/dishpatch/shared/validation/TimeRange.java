package dev.manish.dishpatch.shared.validation;

import static java.lang.annotation.ElementType.ANNOTATION_TYPE;
import static java.lang.annotation.ElementType.TYPE;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A range whose end comes after its start. Put it on a type that implements {@link RangeBounds}.
 * The violation is reported on the end field, named by {@link #field()}. When either end is missing
 * the rule passes; add {@code @NotNull} to the fields that are required.
 *
 * <p>Opening hours that run past midnight, such as 22:00 to 02:00, are not ordered ranges of {@link
 * java.time.LocalTime}; model them with their own rule instead of this one.
 */
@Documented
@Constraint(validatedBy = TimeRangeValidator.class)
@Target({TYPE, ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface TimeRange {

  /**
   * The name of the end field, which the violation is reported on.
   *
   * @return the field name
   */
  String field() default "end";

  /**
   * The message returned to the caller.
   *
   * @return the message
   */
  String message() default "must be after the start";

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
