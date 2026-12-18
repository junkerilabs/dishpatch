package dev.manish.dishpatch.shared.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import java.util.regex.Pattern;

/** Checks {@link PhoneNumber}. */
public final class PhoneNumberValidator implements ConstraintValidator<PhoneNumber, CharSequence> {

  /** E.164: a plus sign, then 7 to 15 digits, the first of which is not zero. */
  private static final Pattern E164 = Pattern.compile("\\+[1-9][0-9]{6,14}");

  /**
   * Whether the value is an E.164 phone number.
   *
   * @param value the value, possibly {@code null}
   * @param context the validation context
   * @return {@code true} for {@code null} or a well-formed number
   */
  @Override
  public boolean isValid(CharSequence value, ConstraintValidatorContext context) {
    return value == null || E164.matcher(value).matches();
  }
}
