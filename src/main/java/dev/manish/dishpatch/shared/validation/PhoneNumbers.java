package dev.manish.dishpatch.shared.validation;

import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberFormat;
import com.google.i18n.phonenumbers.PhoneNumberUtil.ValidationResult;
import com.google.i18n.phonenumbers.Phonenumber.PhoneNumber;
import java.util.Optional;

/** Brings a phone number that another program sent into the one form kept here. */
public final class PhoneNumbers {

  /** Where a number without a country code is from. */
  private static final String HOME = "US";

  private static final PhoneNumberUtil PHONE_NUMBERS = PhoneNumberUtil.getInstance();

  /** Holds only the one function. */
  private PhoneNumbers() {}

  /**
   * Reads a number however it is written.
   *
   * @param written such as {@code (215) 555-0142} or {@code +12155550142}
   * @return the number in E.164 form, or empty when it is none
   */
  public static Optional<String> e164(String written) {
    try {
      PhoneNumber number = PHONE_NUMBERS.parse(written, HOME);
      // Without its area code it reaches nobody.
      return PHONE_NUMBERS.isPossibleNumberWithReason(number) == ValidationResult.IS_POSSIBLE
          ? Optional.of(PHONE_NUMBERS.format(number, PhoneNumberFormat.E164))
          : Optional.empty();
    } catch (NumberParseException notOne) {
      return Optional.empty();
    }
  }
}
