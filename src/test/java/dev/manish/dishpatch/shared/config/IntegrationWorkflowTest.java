package dev.manish.dishpatch.shared.config;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * Keeps the hosted databases' admin logins away from code nobody has merged yet (KAN-268): in the
 * integration workflow, pull requests get a throwaway container and every step that reads a secret
 * is skipped for it. Only runs on a hosted server leave tests out.
 */
class IntegrationWorkflowTest {

  private static final Path WORKFLOW = Path.of(".github/workflows/integration-db.yml");
  private static final String CONTAINER_ONLY = "needs.pick.outputs.database == 'container'";
  private static final String HOSTED_ONLY = "needs.pick.outputs.database != 'container'";

  private static List<Map<String, Object>> pickSteps;
  private static List<Map<String, Object>> integrationSteps;

  @BeforeAll
  static void readWorkflow() throws IOException {
    try (Reader reader = Files.newBufferedReader(WORKFLOW)) {
      Map<String, Object> workflow = new Yaml().load(reader);
      Map<String, Object> jobs = map(workflow.get("jobs"));
      pickSteps = steps(jobs.get("pick"));
      integrationSteps = steps(jobs.get("integration"));
    }
  }

  @Test
  void containerStep_coversEverythingButMain() {
    String condition = String.valueOf(step(pickSteps, "id", "container").get("if"));

    // The whole expression, so an added clause that lets a pull request reach a server fails here.
    assertThat(condition.replaceAll("\\s+", " ").strip())
        .isEqualTo(
            "steps.changes.outputs.markdown-only != 'true' && !(github.ref == 'refs/heads/main'"
                + " && (github.event_name == 'push' || github.event_name == 'workflow_dispatch'))");
  }

  @Test
  void integrationSteps_readSecretsOnlyForHostedServers() {
    List<Map<String, Object>> readingSecrets =
        integrationSteps.stream().filter(step -> step.toString().contains("secrets.")).toList();

    assertThat(readingSecrets).isNotEmpty();
    assertThat(readingSecrets)
        .allSatisfy(step -> assertThat(step.get("if")).isEqualTo(HOSTED_ONLY));
  }

  @Test
  void throwawayDatabase_runsTheSameImageAsTheTests() {
    Map<String, Object> start = step(integrationSteps, "name", "Start a throwaway database");

    assertThat(start.get("if")).isEqualTo(CONTAINER_ONLY);
    assertThat(map(start.get("env")).get("POSTGIS_IMAGE"))
        .isEqualTo(PostgresContainerConfiguration.POSTGIS_IMAGE.asCanonicalNameString());
  }

  @Test
  void tests_areLeftOutOnlyOnHostedServers() {
    Map<String, Object> tests =
        step(integrationSteps, "name", "Migrate and run the integration tests");
    String script = String.valueOf(tests.get("run"));

    // The required check on a pull request runs on a container, so it must keep the whole suite.
    assertThat(map(tests.get("env")).get("TEST_SERVER"))
        .isEqualTo("${{ needs.pick.outputs.database }}");
    assertThat(script).containsOnlyOnce("failsafe.excludes");
    assertThat(script)
        .containsSubsequence(
            "if [ \"$TEST_SERVER\" != container ]; then",
            "-Dfailsafe.excludes=**/api/**,**/e2e/**,**/AuthorizationMatrixIT.java",
            "-Djacoco.skip=true",
            "fi\n",
            "./mvnw");
  }

  private static Map<String, Object> step(
      List<Map<String, Object>> steps, String key, String value) {
    return steps.stream().filter(step -> value.equals(step.get(key))).findFirst().orElseThrow();
  }

  private static List<Map<String, Object>> steps(Object job) {
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> steps = (List<Map<String, Object>>) map(job).get("steps");
    return steps;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(Object value) {
    return (Map<String, Object>) value;
  }
}
