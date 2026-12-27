package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterRole;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;

/**
 * Keeps the brokers' access rules in step with the topics the application uses (KAN-291). The rules
 * name the reply and heartbeat topics and the command topic prefix outright, so changing one in the
 * application without the other would leave printers unable to send or receive.
 */
class BrokerAccessRulesMatchSettingsTest {

  private static final Path APPLICATION_YML = Path.of("src/main/resources/application.yml");

  private static PrintingSettings defaults;

  @BeforeAll
  static void bindDefaults() throws IOException {
    List<PropertySource<?>> documents =
        new YamlPropertySourceLoader()
            .load("application.yml", new FileSystemResource(APPLICATION_YML));
    // Only the first document's defaults; no environment variables, as on a host that sets none.
    PropertySource<?> base = documents.getFirst();
    defaults =
        new Binder(
                ConfigurationPropertySources.from(base),
                new PropertySourcesPlaceholdersResolver(List.of(base)))
            .bind("dishpatch.printing", PrintingSettings.class)
            .get();
  }

  @Test
  void onlyTheBaseDocumentSetsTheTopics() throws IOException {
    List<PropertySource<?>> profiles =
        new YamlPropertySourceLoader()
            .load("application.yml", new FileSystemResource(APPLICATION_YML)).stream()
                .skip(1)
                .toList();

    assertThat(profiles)
        .noneMatch(source -> source.containsProperty("dishpatch.printing.reply-topic"))
        .noneMatch(source -> source.containsProperty("dishpatch.printing.heartbeat-topic"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"docker/mosquitto/acl", "deploy/mosquitto/acl"})
  void printers_mayReadTheirCommandTopicAndWriteTheReplyAndHeartbeatTopics(String acl)
      throws IOException {
    // A printer signs in with its CPU id, which the rules write as %u.
    String cpuId = "CPUID";
    Printer printer = new Printer(UUID.randomUUID(), cpuId, "Kitchen", PrinterRole.KITCHEN);

    assertThat(rules(acl))
        .containsSubsequence(
            "pattern read " + printer.commandTopic().replace(cpuId, "%u"),
            "pattern write " + defaults.replyTopic(),
            "pattern write " + defaults.heartbeatTopic(),
            "pattern write " + PrintingSettings.ownTopic(defaults.replyTopic(), "%u"),
            "pattern write " + PrintingSettings.ownTopic(defaults.heartbeatTopic(), "%u"));
  }

  @Test
  void deployedWorker_mayReadTheReplyAndHeartbeatTopics() throws IOException {
    assertThat(rules("deploy/mosquitto/acl"))
        .contains(
            "topic read " + defaults.replyTopic(),
            "topic read " + defaults.heartbeatTopic(),
            "topic read " + PrintingSettings.ownTopic(defaults.replyTopic(), "+"),
            "topic read " + PrintingSettings.ownTopic(defaults.heartbeatTopic(), "+"));
  }

  @ParameterizedTest
  @ValueSource(strings = {".env.example", "deploy/.env.example"})
  void exampleSettings_keepTheTopicsTheRulesAllow(String file) throws IOException {
    Properties settings = new Properties();
    try (var reader = Files.newBufferedReader(Path.of(file))) {
      settings.load(reader);
    }

    assertThat(settings.getProperty("MQTT_REPLY_TOPIC", defaults.replyTopic()))
        .isEqualTo(defaults.replyTopic());
    assertThat(settings.getProperty("MQTT_HEARTBEAT_TOPIC", defaults.heartbeatTopic()))
        .isEqualTo(defaults.heartbeatTopic());
  }

  /** The file's rules, without comments or blank lines. */
  private static List<String> rules(String acl) throws IOException {
    return Files.readAllLines(Path.of(acl)).stream()
        .map(String::strip)
        .filter(line -> !line.isEmpty() && !line.startsWith("#"))
        .toList();
  }
}
