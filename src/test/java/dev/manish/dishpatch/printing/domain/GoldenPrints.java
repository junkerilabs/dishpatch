package dev.manish.dishpatch.printing.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * The golden prints under {@code src/test/resources/printing/golden}. Run the tests with {@code
 * -Dgolden.update=true} to write the text files again after an intentional layout change, then
 * review the diff.
 */
final class GoldenPrints {

  private static final Path SOURCE = Path.of("src/test/resources/printing/golden");

  private GoldenPrints() {}

  static byte[] read(String name) {
    try (InputStream in =
        Objects.requireNonNull(
            GoldenPrints.class.getResourceAsStream("/printing/golden/" + name), name)) {
      return in.readAllBytes();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * Compares lines with a reviewable text file. Each line is the alignment (L, C, R), then B, T, W
   * and I for bold, tall, wide and inverted, then the printed text between bars, and the value
   * after it when it has one.
   */
  static void assertMatches(List<ReceiptLine> lines, String name) {
    String actual =
        lines.stream().map(GoldenPrints::describe).collect(Collectors.joining("\n", "", "\n"));
    if (Boolean.getBoolean("golden.update")) {
      try {
        Files.writeString(SOURCE.resolve(name), actual, StandardCharsets.UTF_8);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    assertThat(actual).isEqualTo(new String(read(name), StandardCharsets.UTF_8));
  }

  private static String describe(ReceiptLine line) {
    LineStyle style = line.style();
    return "%s%s%s%s%s|%s|%s"
        .formatted(
            style.alignment().name().charAt(0),
            style.bold() ? 'B' : '-',
            style.tall() ? 'T' : '-',
            style.wide() ? 'W' : '-',
            style.inverted() ? 'I' : '-',
            line.text(),
            line.value().isEmpty() ? "" : line.value() + "|");
  }
}
