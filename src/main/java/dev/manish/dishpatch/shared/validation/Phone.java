package dev.manish.dishpatch.shared.validation;

import static java.lang.annotation.ElementType.FIELD;
import static java.lang.annotation.ElementType.PARAMETER;
import static java.lang.annotation.ElementType.RECORD_COMPONENT;
import static java.lang.annotation.ElementType.TYPE_USE;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.Target;

/**
 * The value is a valid phone number written in E.164 form, such as {@code +14155550100}.
 *
 * <p>Checked with Google's libphonenumber, which knows the numbering plan of every country. A null
 * value passes; add {@code @NotNull} when the number is required.
 */
@Documented
@Constraint(validatedBy = PhoneValidator.class)
@Target({FIELD, PARAMETER, RECORD_COMPONENT, TYPE_USE})
@Retention(RUNTIME)
public @interface Phone {

  /**
   * The message when the value is not a valid E.164 number.
   *
   * @return the message
   */
  String message() default "must be a valid phone number in E.164 form, such as +14155550100";

  /**
   * Validation groups, as Bean Validation requires.
   *
   * @return the groups
   */
  Class<?>[] groups() default {};

  /**
   * Payload, as Bean Validation requires.
   *
   * @return the payload
   */
  Class<? extends Payload>[] payload() default {};
}
