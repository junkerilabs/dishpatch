package dev.manish.dishpatch.printing.domain;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Objects;

/** Reads the golden printer bytes kept under {@code src/test/resources/printing/golden}. */
final class GoldenPrints {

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
}
