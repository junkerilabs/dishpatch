package dev.manish.dishpatch.shared.config;

import java.util.stream.Collectors;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/** Prints each configuration problem on its own line when the application refuses to start. */
public final class UnsafeConfigurationFailureAnalyzer
    extends AbstractFailureAnalyzer<UnsafeConfigurationException> {

  @Override
  protected FailureAnalysis analyze(Throwable rootFailure, UnsafeConfigurationException cause) {
    String description =
        cause.problems().stream()
            .map(problem -> "  - " + problem)
            .collect(
                Collectors.joining(
                    System.lineSeparator(),
                    "The application refused to start because of its configuration:"
                        + System.lineSeparator(),
                    ""));
    return new FailureAnalysis(
        description,
        "Set the variables listed above (see .env.example and docs/operations/environments.md)"
            + " and start the application again.",
        cause);
  }
}
