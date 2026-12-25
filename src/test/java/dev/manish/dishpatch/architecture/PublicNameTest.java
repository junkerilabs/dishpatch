package dev.manish.dishpatch.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * People see the platform's public name, never the code's own (KAN-337). Text that needs the name
 * takes it from {@code dishpatch.branding.name}; most text does without one.
 */
class PublicNameTest {

  /** The name as a word of its own, so class names such as {@code DishpatchFee} don't count. */
  private static final Pattern CODE_NAME = Pattern.compile("\\bDishpatch\\b");

  private static final Pattern COMMENT = Pattern.compile("\\s*(\\*|/\\*|//|#).*");

  private static final Path MAIN = Path.of("src", "main");

  @Test
  void textPeopleSee_doesNotUseTheCodesName() throws IOException {
    try (Stream<Path> code = Files.walk(MAIN.resolve("java"));
        Stream<Path> templates = Files.walk(MAIN.resolve("resources").resolve("templates"))) {
      Stream<Path> settings =
          Stream.of(
              MAIN.resolve("resources").resolve("application.yml"),
              Path.of("docs", "api", "openapi.json"),
              Path.of("deploy", "compose.yaml"),
              Path.of("deploy", ".env.example"),
              Path.of(".env.example"));
      List<String> uses =
          Stream.of(code, templates, settings)
              .flatMap(files -> files)
              .filter(Files::isRegularFile)
              .flatMap(PublicNameTest::uses)
              .toList();

      assertThat(uses).isEmpty();
    }
  }

  /** The file's lines, comments aside, that hold the code's name. */
  private static Stream<String> uses(Path file) {
    try {
      return Files.readAllLines(file).stream()
          .filter(line -> CODE_NAME.matcher(line).find() && !COMMENT.matcher(line).matches())
          .map(line -> "%s: %s".formatted(file, line.strip()));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
