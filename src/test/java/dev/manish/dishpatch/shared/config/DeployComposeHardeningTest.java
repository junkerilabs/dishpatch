package dev.manish.dishpatch.shared.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.LIST;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

/**
 * Keeps the deployment's database on a network of its own, and its helper containers and the
 * printers' broker pinned and locked down (KAN-284), so a compromised broker, Mailpit or Stripe
 * forwarder can't reach the database, and a re-pushed image tag can't change what runs.
 */
class DeployComposeHardeningTest {

  /** Every container but the app, which the app's own image checks cover. */
  private static final List<String> HELPERS =
      List.of("postgres", "database-setup", "mailpit", "stripe-forward", "mosquitto");

  private static Map<String, Object> services;
  private static Map<String, Object> networks;

  @BeforeAll
  static void readCompose() throws IOException {
    try (Reader reader = Files.newBufferedReader(Path.of("deploy/compose.yaml"))) {
      Map<String, Object> compose = new Yaml().load(reader);
      services = map(compose.get("services"));
      networks = map(compose.get("networks"));
    }
  }

  @Test
  void databaseNetwork_isInternal() {
    assertThat(map(networks.get("database"))).containsEntry("internal", true);
  }

  @Test
  void database_isOnlyOnTheDatabaseNetwork() {
    assertThat(networksOf("postgres")).containsExactly("database");
  }

  @Test
  void app_reachesTheDatabaseAndKeepsTheDefaultNetwork() {
    assertThat(networksOf("app")).containsExactlyInAnyOrder("default", "database");
  }

  /** Every service other than the app and the database stays off the database network. */
  @Test
  void otherServices_cannotReachTheDatabase() {
    assertThat(services.keySet())
        .filteredOn(name -> !Set.of("app", "postgres").contains(name))
        .isNotEmpty()
        .allSatisfy(name ->
            assertThat(networksOf(name)).as("%s's networks", name).doesNotContain("database"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"postgres", "database-setup", "mailpit", "stripe-forward", "mosquitto"})
  void helper_isPinnedByDigest(String name) {
    assertThat((String) service(name).get("image"))
        .as("%s's image", name)
        .matches("[a-z0-9./-]+:[A-Za-z0-9._-]+@sha256:[0-9a-f]{64}");
  }

  @ParameterizedTest
  @ValueSource(strings = {"postgres", "database-setup", "mailpit", "stripe-forward", "mosquitto"})
  void helper_runsLockedDown(String name) {
    Map<String, Object> helper = service(name);

    assertThat(helper)
        .as("%s", name)
        .containsEntry("read_only", true)
        .containsEntry("cap_drop", List.of("ALL"))
        .containsEntry("security_opt", List.of("no-new-privileges:true"));
    assertThat(helper.get("user"))
        .as("%s runs as a non-root user", name)
        .isNotNull()
        .asString()
        .isNotIn("root", "0", "0:0");
  }

  @Test
  void helperList_coversEveryServiceButTheApp() {
    assertThat(services.keySet())
        .containsExactlyInAnyOrderElementsOf(
            Stream.concat(HELPERS.stream(), Stream.of("app")).toList());
  }

  @Test
  void broker_writesOnlyToItsDataVolumeAndMemoryItOwns() {
    Map<String, Object> broker = service("mosquitto");

    assertThat(broker.get("user")).isEqualTo("1883:1883");
    assertThat(broker.get("tmpfs"))
        .asInstanceOf(LIST)
        .containsExactlyInAnyOrder(
            "/tmp:uid=1883,gid=1883,mode=0700",
            "/mosquitto/auth:uid=1883,gid=1883,mode=0700",
            "/mosquitto/conf.d:uid=1883,gid=1883,mode=0700");
  }

  /** A service with no networks key is on the default network only. */
  private static List<Object> networksOf(String name) {
    Object declared = service(name).get("networks");
    if (declared == null) {
      return List.of("default");
    }
    if (declared instanceof Map<?, ?> named) {
      return List.copyOf(named.keySet());
    }
    return List.copyOf((List<?>) declared);
  }

  private static Map<String, Object> service(String name) {
    assertThat(services).as("deploy/compose.yaml services").containsKey(name);
    return map(services.get(name));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(Object value) {
    return (Map<String, Object>) value;
  }
}
