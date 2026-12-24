package dev.manish.dishpatch.shared.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Keeps the deploy workflow's test runs startable. surefire's test JVM gets its arguments from
 * goals bound to the lifecycle (the Mockito agent's path from dependency:properties, JaCoCo's
 * argLine), so a Maven call that runs surefire:test without a lifecycle phase fails before any test
 * starts, as the first staging scan did on Dec 24 (KAN-198).
 */
class DeployWorkflowTest {

  private static final Path WORKFLOW = Path.of(".github/workflows/deploy.yml");

  /** One Maven call: ./mvnw and its arguments, including continuation lines. */
  private static final Pattern MAVEN_CALL = Pattern.compile("\\./mvnw(?:[^\\n]*\\\\\\n)*[^\\n]*");

  @Test
  void surefireTest_alwaysRunsWithTestCompileInTheSameCall() throws IOException {
    List<String> surefireCalls =
        MAVEN_CALL
            .matcher(Files.readString(WORKFLOW))
            .results()
            .map(match -> match.group())
            .filter(call -> call.contains("surefire:test"))
            .toList();

    assertThat(surefireCalls).isNotEmpty();
    assertThat(surefireCalls).allSatisfy(call -> assertThat(call).contains("test-compile"));
  }
}
