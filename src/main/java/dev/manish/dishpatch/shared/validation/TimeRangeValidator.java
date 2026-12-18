package dev.manish.dishpatch.shared.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/** Checks {@link TimeRange}. */
public final class TimeRangeValidator implements ConstraintValidator<TimeRange, RangeBounds<?>> {

  /** The end field the violation is reported on. */
  private String field = "end";

  /**
   * Reads the constraint's settings.
   *
   * @param constraint the annotation on the validated type
   */
  @Override
  public void initialize(TimeRange constraint) {
    field = constraint.field();
  }

  /**
   * Whether the range ends after it starts.
   *
   * @param value the range, possibly {@code null}
   * @param context the validation context
   * @return {@code true} for {@code null}, a range with a missing end, or an ordered range
   */
  @Override
  public boolean isValid(RangeBounds<?> value, ConstraintValidatorContext context) {
    if (value == null || isOrdered(value)) {
      return true;
    }
    context.disableDefaultConstraintViolation();
    context
        .buildConstraintViolationWithTemplate(context.getDefaultConstraintMessageTemplate())
        .addPropertyNode(field)
        .addConstraintViolation();
    return false;
  }

  /**
   * Whether the start comes before the end.
   *
   * @param range the range
   * @param <T> the type of the ends
   * @return {@code true} if either end is missing or the start is earlier
   */
  private static <T extends Comparable<? super T>> boolean isOrdered(RangeBounds<T> range) {
    T start = range.rangeStart();
    T end = range.rangeEnd();
    return start == null || end == null || start.compareTo(end) < 0;
  }
}
