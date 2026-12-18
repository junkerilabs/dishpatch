package dev.manish.dishpatch.shared.error;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Every error code the application can return, checked once at startup.
 *
 * <p>Codes must be {@code UPPER_SNAKE_CASE} and unique across all modules, because clients branch
 * on them. The catalogue is published in the OpenAPI document.
 */
public final class ErrorCatalog {

  /** The form every code must have. */
  private static final Pattern CODE_FORMAT = Pattern.compile("[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)*");

  /** The codes, sorted by name. */
  private final List<ErrorCode> codes;

  /**
   * Builds the catalogue from every registered set.
   *
   * @param sets the sets the modules registered
   * @throws IllegalStateException if a code has the wrong form or two codes share a name
   */
  public ErrorCatalog(Collection<ErrorCodeSet> sets) {
    Map<String, ErrorCode> byName = new HashMap<>();
    for (ErrorCodeSet set : sets) {
      for (ErrorCode code : set.codes()) {
        if (!CODE_FORMAT.matcher(code.name()).matches()) {
          throw new IllegalStateException("Error code " + code.name() + " is not UPPER_SNAKE_CASE");
        }
        ErrorCode existing = byName.putIfAbsent(code.name(), code);
        if (existing != null && !existing.equals(code)) {
          throw new IllegalStateException(
              "Error code "
                  + code.name()
                  + " is declared by both "
                  + existing.getClass().getName()
                  + " and "
                  + code.getClass().getName());
        }
      }
    }
    this.codes = byName.values().stream().sorted(Comparator.comparing(ErrorCode::name)).toList();
  }

  /**
   * Every code, sorted by name.
   *
   * @return the codes
   */
  public List<ErrorCode> codes() {
    return codes;
  }
}
