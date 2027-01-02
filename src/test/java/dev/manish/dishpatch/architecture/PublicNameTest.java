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

  private static final Pattern COMMENT = Pattern.compile("\\s*(\\*|/\\*|//|#|--).*");

  @Test
  void textPeopleSee_doesNotUseTheCodesName() throws IOException {
    try (Stream<Path> main = Files.walk(Path.of("src", "main"));
        Stream<Path> deploy = Files.walk(Path.of("deploy"))) {
      Stream<Path> documents =
          Stream.of(Path.of("docs", "api", "openapi.json"), Path.of(".env.example"));
      List<String> uses =
          Stream.of(main, deploy, documents)
              .flatMap(files -> files)
              .filter(Files::isRegularFile)
              // A picture in an email has no lines to read.
              .filter(file -> !file.toString().endsWith(".png"))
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
