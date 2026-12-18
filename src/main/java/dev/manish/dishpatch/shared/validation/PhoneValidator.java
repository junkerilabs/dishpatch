package dev.manish.dishpatch.shared.validation;

import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberFormat;
import com.google.i18n.phonenumbers.Phonenumber.PhoneNumber;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/** Checks {@link Phone} with libphonenumber. */
public class PhoneValidator implements ConstraintValidator<Phone, String> {

  private static final PhoneNumberUtil PHONE_NUMBERS = PhoneNumberUtil.getInstance();

  @Override
  public boolean isValid(String value, ConstraintValidatorContext context) {
    if (value == null) {
      return true;
    }
    try {
      PhoneNumber number = PHONE_NUMBERS.parse(value, null);
      return PHONE_NUMBERS.isValidNumber(number)
          && PHONE_NUMBERS.format(number, PhoneNumberFormat.E164).equals(value);
    } catch (NumberParseException unparseable) {
      return false;
    }
  }
}
