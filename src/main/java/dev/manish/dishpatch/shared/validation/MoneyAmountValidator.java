package dev.manish.dishpatch.shared.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import java.math.BigDecimal;

/** Checks {@link MoneyAmount}. */
public final class MoneyAmountValidator implements ConstraintValidator<MoneyAmount, BigDecimal> {

  /** The most digits before the decimal point, matching the {@code numeric(12, 2)} columns. */
  static final int WHOLE_DIGITS = 10;

  /** The most digits after the decimal point. */
  static final int FRACTION_DIGITS = 2;

  /** Message used when the constraint accepts negative amounts. */
  static final String SIGNED_MESSAGE =
      "must be an amount of at most 10 whole digits and 2 decimal places";

  /** Whether the constraint accepts amounts below zero. */
  private boolean allowNegative;

  /**
   * Reads the constraint's settings.
   *
   * @param constraint the annotation on the validated element
   */
  @Override
  public void initialize(MoneyAmount constraint) {
    allowNegative = constraint.allowNegative();
  }

  /**
   * Whether the value is a valid amount.
   *
   * @param value the value, possibly {@code null}
   * @param context the validation context
   * @return {@code true} for {@code null} or a valid amount
   */
  @Override
  public boolean isValid(BigDecimal value, ConstraintValidatorContext context) {
    if (value == null) {
      return true;
    }
    BigDecimal amount = value.stripTrailingZeros();
    int fraction = Math.max(amount.scale(), 0);
    int whole = amount.precision() - amount.scale();
    boolean valid =
        fraction <= FRACTION_DIGITS
            && whole <= WHOLE_DIGITS
            && (allowNegative || amount.signum() >= 0);
    if (!valid && allowNegative) {
      context.disableDefaultConstraintViolation();
      context.buildConstraintViolationWithTemplate(SIGNED_MESSAGE).addConstraintViolation();
    }
    return valid;
  }
}
