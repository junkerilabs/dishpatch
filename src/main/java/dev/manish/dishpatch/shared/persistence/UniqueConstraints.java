package dev.manish.dishpatch.shared.persistence;

import java.util.function.Supplier;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Turns a violated unique constraint into a domain error. The constraint is the check, so two
 * requests for the same value cannot both win; any other integrity failure is passed on.
 */
public final class UniqueConstraints {

  private UniqueConstraints() {}

  /**
   * Runs a save and translates a violation of the named constraint.
   *
   * @param save the save, flushed so the database checks it now
   * @param constraint the unique constraint's name
   * @param taken the error to throw when that constraint is violated
   * @param <T> what the save returns
   * @return what the save returned
   */
  public static <T> T save(
      Supplier<T> save, String constraint, Supplier<? extends RuntimeException> taken) {
    try {
      return save.get();
    } catch (DataIntegrityViolationException e) {
      if (violates(e, constraint)) {
        throw taken.get();
      }
      throw e;
    }
  }

  /**
   * Whether a failed save broke the named constraint, for a caller that answers with something
   * other than an error.
   *
   * @param e the failure
   * @param constraint the unique constraint's name
   * @return true when it was that constraint
   */
  public static boolean violates(DataIntegrityViolationException e, String constraint) {
    return String.valueOf(e.getMessage()).contains(constraint);
  }
}
