package dev.manish.dishpatch.shared.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class PictureHeaderTest {

  @Test
  void read_allowedFormats_givesTheirTypeAndSize() {
    assertThat(PictureHeader.read(TestPictures.picture("jpg", 40, 30)))
        .contains(new PictureHeader(ImageFormat.JPEG, 40, 30));
    assertThat(PictureHeader.read(TestPictures.picture("png", 7, 9)))
        .contains(new PictureHeader(ImageFormat.PNG, 7, 9));
    assertThat(PictureHeader.read(TestPictures.WEBP))
        .contains(new PictureHeader(ImageFormat.WEBP, 1, 1));
  }

  @Test
  void read_anythingElse_isEmpty() {
    byte[] png = TestPictures.picture("png", 7, 9);

    assertThat(PictureHeader.read(TestPictures.picture("gif", 7, 9))).isEmpty();
    assertThat(PictureHeader.read("<svg xmlns='x'/>".getBytes(StandardCharsets.UTF_8))).isEmpty();
    assertThat(PictureHeader.read(new byte[0])).isEmpty();
    assertThat(PictureHeader.read(Arrays.copyOf(png, 12))).isEmpty();
  }
}
