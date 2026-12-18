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
 * An amount of money in a currency with cents: at most {@value MoneyAmountValidator#WHOLE_DIGITS}
 * whole digits and {@value MoneyAmountValidator#FRACTION_DIGITS} decimal places, and not negative
 * unless {@link #allowNegative()} says so. Trailing zeros do not count, so {@code 12.50} and {@code
 * 12.500} are both accepted. {@code null} is valid; add {@code @NotNull} when the value is
 * required.
 *
 * <p>Amounts are {@link java.math.BigDecimal}, never {@code double}.
 */
@Documented
@Constraint(validatedBy = MoneyAmountValidator.class)
@Target({FIELD, METHOD, PARAMETER, ANNOTATION_TYPE, TYPE_USE})
@Retention(RetentionPolicy.RUNTIME)
public @interface MoneyAmount {

  /**
   * Whether amounts below zero are accepted, for example for an adjustment.
   *
   * @return {@code true} to accept negative amounts
   */
  boolean allowNegative() default false;

  /**
   * The message returned to the caller.
   *
   * @return the message
   */
  String message() default
      "must be an amount of at most 10 whole digits and 2 decimal places, not below zero";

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
