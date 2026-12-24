package dev.manish.dishpatch.shared.media;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Base64;
import javax.imageio.ImageIO;

/** Small real pictures for the tests that read a file. */
final class TestPictures {

  /** A lossy WebP picture of one pixel; the JDK can't write WebP. */
  static final byte[] WEBP =
      Base64.getDecoder().decode("UklGRiIAAABXRUJQVlA4IBYAAAAwAQCdASoBAAEADsD+JaQAA3AAAAAA");

  private TestPictures() {}

  /**
   * A black picture.
   *
   * @param format {@code png}, {@code jpg} or {@code gif}
   * @param width the width in pixels
   * @param height the height in pixels
   * @return the file
   */
  static byte[] picture(String format, int width, int height) {
    ByteArrayOutputStream file = new ByteArrayOutputStream();
    try {
      ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), format, file);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return file.toByteArray();
  }

  /**
   * A bucket's settings with a fresh login.
   *
   * @param endpoint the server's address
   * @return the settings
   */
  static MediaProperties.Bucket bucket(String endpoint, String accessKeyId, String secret) {
    return new MediaProperties.Bucket(
        endpoint, "us-east-1", "pictures", accessKeyId, secret, "https://pictures.example/", true);
  }
}
