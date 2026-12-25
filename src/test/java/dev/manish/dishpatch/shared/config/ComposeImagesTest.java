package dev.manish.dishpatch.shared.config;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Keeps the PostgreSQL image in the Compose files for local development and deployment the same as
 * the one the tests run, so every environment is on the same PostgreSQL and PostGIS versions.
 */
class ComposeImagesTest {

  // An anchor (&name) before the image lets other services reuse it by reference. The deployment
  // also pins it by digest after the tag (KAN-284), which this compares without.
  private static final Pattern POSTGIS_IMAGE =
      Pattern.compile("(?m)^\\s+image:\\s*(?:&\\S+\\s+)?(postgis/[^@\\s]+)");

  @ParameterizedTest
  @ValueSource(strings = {"docker-compose.yml", "deploy/compose.yaml"})
  void composeFile_runsTheSamePostgresImageAsTheTests(String composeFile) throws IOException {
    Matcher matcher = POSTGIS_IMAGE.matcher(Files.readString(Path.of(composeFile)));
    List<String> images = matcher.results().map(match -> match.group(1)).toList();

    assertThat(images)
        .containsExactly(PostgresContainerConfiguration.POSTGIS_IMAGE.asCanonicalNameString());
  }
}
