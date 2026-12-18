package dev.manish.dishpatch.shared.config;

import java.io.Serial;
import java.util.List;

/** Thrown at startup when the configuration is missing values or is unsafe to run with. */
public final class UnsafeConfigurationException extends RuntimeException {

  @Serial private static final long serialVersionUID = 1L;

  /** The problems found, kept as an unmodifiable list. */
  private final transient List<String> problems;

  /**
   * Creates the exception.
   *
   * @param problems what is wrong, one problem per entry
   */
  public UnsafeConfigurationException(List<String> problems) {
    super("Unsafe configuration: " + String.join(" ", problems));
    this.problems = List.copyOf(problems);
  }

  /**
   * What is wrong with the configuration.
   *
   * @return the problems, one per entry
   */
  public List<String> problems() {
    return problems;
  }
}
