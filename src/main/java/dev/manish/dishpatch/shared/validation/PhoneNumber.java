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
 * A phone number in E.164 international format: a plus sign, a country code that does not start
 * with zero, and at most 15 digits in all, with no spaces or punctuation. Clients format what the
 * user typed before sending it. {@code null} is valid; add {@code @NotNull} when the value is
 * required.
 *
 * <p>The rule checks the format only. Whether the number exists is checked by sending it a code.
 */
@BoundedLength
@Documented
@Constraint(validatedBy = PhoneNumberValidator.class)
@Target({FIELD, METHOD, PARAMETER, ANNOTATION_TYPE, TYPE_USE})
@Retention(RetentionPolicy.RUNTIME)
public @interface PhoneNumber {

  /**
   * The message returned to the caller.
   *
   * @return the message
   */
  String message() default "must be an international phone number such as +15551234567";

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
