package dev.manish.dishpatch.shared.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import java.util.regex.Pattern;

/** Checks {@link Slug}. */
public final class SlugValidator implements ConstraintValidator<Slug, CharSequence> {

  /** The longest slug accepted. */
  static final int MAX_LENGTH = 64;

  /** Lowercase letters and digits in groups joined by single hyphens. */
  private static final Pattern SLUG = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");

  /**
   * Whether the value is a slug.
   *
   * @param value the value, possibly {@code null}
   * @param context the validation context
   * @return {@code true} for {@code null} or a slug of at most the maximum length
   */
  @Override
  public boolean isValid(CharSequence value, ConstraintValidatorContext context) {
    return value == null || (value.length() <= MAX_LENGTH && SLUG.matcher(value).matches());
  }
}
