package dev.manish.dishpatch.shared.error;

import java.net.URI;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/**
 * A stable, machine-readable error code that clients may branch on.
 *
 * <p>Each module lists its own codes in an enum that implements this interface, so modules never
 * edit a shared list. The platform's own codes are in {@link PlatformErrorCode}.
 */
public interface ErrorCode {

  /** Problem property that carries the code, as set in ADR 0012. */
  String PROPERTY = "code";

  /**
   * The code itself, in {@code UPPER_SNAKE_CASE}. Enum constants supply it.
   *
   * @return the code
   */
  String name();

  /**
   * The status the code is returned with.
   *
   * @return the HTTP status
   */
  HttpStatus status();

  /**
   * The summary that is the same for every occurrence of the code.
   *
   * @return the title
   */
  String title();

  /**
   * Builds the problem document for this code: its status, title, a {@code type} of {@code
   * /problems/{code-in-kebab-case}} and the {@code code} property.
   *
   * @param detail what went wrong in this occurrence, for people to read
   * @return the problem document
   */
  default ProblemDetail toProblem(String detail) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status(), detail);
    problem.setTitle(title());
    problem.setType(URI.create("/problems/" + name().toLowerCase(Locale.ROOT).replace('_', '-')));
    problem.setProperty(PROPERTY, name());
    return problem;
  }
}
