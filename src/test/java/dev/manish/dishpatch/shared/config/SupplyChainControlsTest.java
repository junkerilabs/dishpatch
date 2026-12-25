package dev.manish.dishpatch.shared.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * Keeps the build's supply-chain controls in place (KAN-289): the Maven download is checked against
 * a pinned SHA-256, every published image gets a signed build provenance and SBOM, the deployed
 * image is rescanned every day, and the production image is built without the Swagger UI.
 */
class SupplyChainControlsTest {

  @Test
  void mavenWrapper_pinsTheDistributionsSha256() throws IOException {
    assertThat(Files.readString(Path.of(".mvn/wrapper/maven-wrapper.properties")))
        .containsPattern("(?m)^distributionSha256Sum=[0-9a-f]{64}$");
  }

  /**
   * The pinned checksum is the .zip's. Without unzip the wrapper fetches the .tar.gz, whose
   * checksum differs, so an image build that downloads Maven would always be refused.
   */
  @Test
  void imageBuild_downloadsTheZipTheChecksumIsFor() throws IOException {
    assertThat(Files.readString(Path.of(".mvn/wrapper/maven-wrapper.properties")))
        .containsPattern("(?m)^distributionUrl=\\S+-bin\\.zip$");
    String dockerfile = Files.readString(Path.of("Dockerfile"));
    int wrapperRun = dockerfile.indexOf("./mvnw");
    assertThat(wrapperRun).isPositive();
    // In the same stage as the wrapper, between that stage's FROM and the wrapper's run.
    assertThat(dockerfile.substring(dockerfile.lastIndexOf("\nFROM ", wrapperRun), wrapperRun))
        .contains("install -y --no-install-recommends unzip");
  }

  @Test
  void ci_testsTheWrappersChecksumCheck() throws IOException {
    assertThat(Files.readString(Path.of(".github/workflows/ci.yml")))
        .contains("run: scripts/maven-wrapper-checksum-test.sh");
  }

  @Test
  void publishJob_signsProvenanceAndSbomForThePushedDigest() throws IOException {
    Map<String, Object> publish = job(".github/workflows/deploy.yml", "publish");

    assertThat(map(publish.get("permissions")))
        .containsEntry("id-token", "write")
        .containsEntry("attestations", "write");
    List<Map<String, Object>> steps = steps(publish);
    assertThat(steps)
        .anySatisfy(step -> assertThat((String) step.get("run")).contains("--format cyclonedx"));
    assertThat(steps)
        .filteredOn(step -> String.valueOf(step.get("uses")).startsWith("actions/attest-"))
        .extracting(step -> String.valueOf(step.get("uses")).replaceAll("@.*", ""))
        .containsExactlyInAnyOrder("actions/attest-build-provenance", "actions/attest-sbom");
    assertThat(steps)
        .filteredOn(step -> String.valueOf(step.get("uses")).startsWith("actions/attest-"))
        .allSatisfy(step -> {
          assertThat(String.valueOf(step.get("uses"))).matches("[^@]+@[0-9a-f]{40}");
          assertThat(map(step.get("with")))
              .containsEntry("subject-digest", "${{ steps.push.outputs.digest }}");
        });
  }

  @Test
  void deployedImage_isRescannedEveryDayWithTheSameGate() throws IOException {
    Map<?, ?> workflow = load(".github/workflows/image-rescan.yml");
    // SnakeYAML reads the bare key "on" as the boolean true.
    Object triggers = workflow.containsKey("on") ? workflow.get("on") : workflow.get(Boolean.TRUE);

    assertThat(map(triggers)).containsKey("schedule");
    assertThat(steps(job(".github/workflows/image-rescan.yml", "rescan")))
        .anySatisfy(step ->
            assertThat((String) step.get("run"))
                .contains("--severity HIGH,CRITICAL", "--ignore-unfixed", "--exit-code 1"));
  }

  @Test
  void productionImage_isBuiltWithoutTheSwaggerUi() throws IOException {
    String dockerfile = Files.readString(Path.of("Dockerfile"));

    assertThat(dockerfile).contains("-Dproduction package").contains("swagger-ui");
    String pom = Files.readString(Path.of("pom.xml"));
    String mainDependencies =
        pom.substring(pom.indexOf("\n  <dependencies>"), pom.indexOf("\n  </dependencies>"));
    assertThat(mainDependencies)
        .contains("springdoc-openapi-starter-webmvc-api")
        .doesNotContain("springdoc-openapi-starter-webmvc-ui");
    assertThat(pom).contains("<name>!production</name>");
  }

  private static Map<String, Object> job(String workflow, String name) throws IOException {
    return map(map(load(workflow).get("jobs")).get(name));
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> steps(Map<String, Object> job) {
    return (List<Map<String, Object>>) job.get("steps");
  }

  private static Map<String, Object> load(String workflow) throws IOException {
    try (Reader reader = Files.newBufferedReader(Path.of(workflow))) {
      return new Yaml().load(reader);
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(Object value) {
    return (Map<String, Object>) value;
  }
}
