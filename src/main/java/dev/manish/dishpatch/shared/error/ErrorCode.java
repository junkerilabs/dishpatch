package dev.manish.dishpatch.shared.error;

import java.net.URI;
import java.util.Locale;
import org.springframework.http.HttpStatus;

/**
 * A stable, machine-readable reason for an error response.
 *
 * <p>Each module declares its codes in an enum that implements this interface. The enum constant's
 * name is the code, in {@code UPPER_SNAKE_CASE}, and it never changes once released: clients branch
 * on it. The problem {@code type} is derived from it, for example {@code /problems/not-found}.
 */
public interface ErrorCode {

  /** Prefix of every problem type URI. */
  String TYPE_PREFIX = "/problems/";

  /**
   * The code itself, in {@code UPPER_SNAKE_CASE}. Enums implement this with their constant name.
   *
   * @return the code
   */
  String name();

  /**
   * The HTTP status this code is returned with.
   *
   * @return the status
   */
  HttpStatus status();

  /**
   * A short, human-readable summary that is the same for every occurrence of the code.
   *
   * @return the title
   */
  String title();

  /**
   * The problem type URI for this code: {@code /problems/} and the code in kebab case.
   *
   * @return the type URI
   */
  default URI type() {
    return URI.create(TYPE_PREFIX + name().toLowerCase(Locale.ROOT).replace('_', '-'));
  }
}
