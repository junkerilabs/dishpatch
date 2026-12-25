package dev.manish.dishpatch.shared.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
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

  @Test
  void read_startOfLargePicture_isEnough() {
    byte[] jpeg = TestPictures.withComment(TestPictures.picture("jpg", 40, 30), 300_000);
    byte[] png = TestPictures.picture("png", 700, 900);

    assertThat(PictureHeader.read(jpeg)).contains(new PictureHeader(ImageFormat.JPEG, 40, 30));
    assertThat(PictureHeader.read(Arrays.copyOf(png, 40)))
        .contains(new PictureHeader(ImageFormat.PNG, 700, 900));
    assertThat(PictureHeader.read(Arrays.copyOf(TestPictures.WEBP, 30)))
        .contains(new PictureHeader(ImageFormat.WEBP, 1, 1));
  }

  @Test
  void read_sizeAfterTheGivenStart_isEmpty() {
    byte[] jpeg = TestPictures.withComment(TestPictures.picture("jpg", 40, 30), 300_000);

    assertThat(PictureHeader.read(Arrays.copyOf(jpeg, 200_000))).isEmpty();
  }

  @Test
  void read_otherWebpKinds_giveTheirSize() {
    // An extended file of 641 by 481 pixels, and a lossless one of 3 by 5.
    byte[] extended = webp("VP8X", 0, 0, 0, 0, 0x80, 2, 0, 0xE0, 1, 0);
    byte[] lossless = webp("VP8L", 0x2F, 2, 0, 1, 0, 0, 0, 0, 0, 0);

    assertThat(PictureHeader.read(extended))
        .contains(new PictureHeader(ImageFormat.WEBP, 641, 481));
    assertThat(PictureHeader.read(lossless)).contains(new PictureHeader(ImageFormat.WEBP, 3, 5));
    assertThat(PictureHeader.read(webp("EXIF", 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))).isEmpty();
  }

  private static byte[] webp(String chunk, int... content) {
    ByteArrayOutputStream file = new ByteArrayOutputStream();
    file.writeBytes("RIFF____WEBP".getBytes(StandardCharsets.US_ASCII));
    file.writeBytes(chunk.getBytes(StandardCharsets.US_ASCII));
    file.writeBytes(new byte[] {(byte) content.length, 0, 0, 0});
    for (int value : content) {
      file.write(value);
    }
    return file.toByteArray();
  }
}
