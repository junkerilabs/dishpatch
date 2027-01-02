package dev.manish.dishpatch.shared.media;

import static org.assertj.core.api.Assertions.assertThat;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.drew.metadata.exif.GpsDirectory;
import com.drew.metadata.icc.IccDirectory;
import java.awt.color.ColorSpace;
import java.awt.color.ICC_Profile;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class PictureMetadataTest {

  private static final byte[] SECRET = "40.4406N 79.9959W".getBytes(StandardCharsets.US_ASCII);

  @Test
  void jpeg_losesPlaceCameraAndComments_andKeepsItsColorsAndWhichWayIsUp() throws Exception {
    byte[] plain = TestPictures.picture("jpg", 40, 30);
    byte[] profile = ICC_Profile.getInstance(ColorSpace.CS_sRGB).getData();
    byte[] photo =
        insert(
            plain,
            2,
            segment(0xE1, "Exif\0\0", exifWithPlace(6)),
            segment(0xE1, "http://ns.adobe.com/xap/1.0/\0", SECRET),
            segment(0xE2, "ICC_PROFILE\0", concat(new byte[] {1, 1}, profile)),
            segment(0xE2, "MPF\0", SECRET),
            segment(0xED, "Photoshop 3.0\0", SECRET),
            segment(0xFE, "", SECRET));
    // Some phones put a second picture, with its own place, behind the first.
    photo = concat(photo, photo);
    assertThat(read(photo).containsDirectoryOfType(GpsDirectory.class)).isTrue();

    byte[] cleaned = cleaned(ImageFormat.JPEG, photo);

    assertThat(contains(cleaned, SECRET)).isFalse();
    Metadata left = read(cleaned);
    assertThat(left.containsDirectoryOfType(GpsDirectory.class)).isFalse();
    assertThat(left.containsDirectoryOfType(IccDirectory.class)).isTrue();
    ExifIFD0Directory exif = left.getFirstDirectoryOfType(ExifIFD0Directory.class);
    assertThat(exif.getTagCount()).isEqualTo(1);
    assertThat(exif.getInt(ExifIFD0Directory.TAG_ORIENTATION)).isEqualTo(6);
    assertSamePicture(plain, cleaned);
    assertThat(cleaned(ImageFormat.JPEG, cleaned)).isEqualTo(cleaned);
  }

  @Test
  void progressiveJpeg_keepsEveryScan() throws Exception {
    ByteArrayOutputStream file = new ByteArrayOutputStream();
    var writer = ImageIO.getImageWritersByFormatName("jpg").next();
    var how = writer.getDefaultWriteParam();
    how.setProgressiveMode(javax.imageio.ImageWriteParam.MODE_DEFAULT);
    var picture =
        new java.awt.image.BufferedImage(64, 48, java.awt.image.BufferedImage.TYPE_INT_RGB);
    for (int x = 0; x < 64; x++) {
      for (int y = 0; y < 48; y++) {
        picture.setRGB(x, y, x * y * 7919);
      }
    }
    try (var out = ImageIO.createImageOutputStream(file)) {
      writer.setOutput(out);
      writer.write(null, new javax.imageio.IIOImage(picture, null, null), how);
    }
    writer.dispose();

    assertSamePicture(file.toByteArray(), cleaned(ImageFormat.JPEG, file.toByteArray()));
  }

  @Test
  void pictureWithNothingInIt_staysTheSame() {
    byte[] jpeg = TestPictures.picture("jpg", 40, 30);
    byte[] png = TestPictures.picture("png", 40, 30);

    assertThat(cleaned(ImageFormat.JPEG, jpeg)).isEqualTo(jpeg);
    assertThat(cleaned(ImageFormat.PNG, png)).isEqualTo(png);
    assertThat(cleaned(ImageFormat.WEBP, TestPictures.WEBP)).isEqualTo(TestPictures.WEBP);
  }

  @Test
  void png_losesItsTextsAndExif() throws Exception {
    byte[] plain = TestPictures.picture("png", 40, 30);
    int afterHeader = 8 + 25;
    byte[] file =
        insert(
            plain,
            afterHeader,
            chunk("eXIf", SECRET),
            chunk("tEXt", SECRET),
            chunk("iTXt", SECRET));

    byte[] cleaned = cleaned(ImageFormat.PNG, concat(file, SECRET));

    assertThat(cleaned).isEqualTo(plain);
  }

  @Test
  void webp_losesItsExif_andSaysSo() {
    byte[] picture = Arrays.copyOfRange(TestPictures.WEBP, 12, TestPictures.WEBP.length);
    byte[] flags = {0x0C, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    byte[] file =
        webp(
            concat(
                riffChunk("VP8X", flags),
                picture,
                riffChunk("EXIF", SECRET),
                riffChunk("XMP ", SECRET)));

    byte[] cleaned = cleaned(ImageFormat.WEBP, file);

    assertThat(cleaned).isEqualTo(webp(concat(riffChunk("VP8X", new byte[10]), picture)));
    assertThat(PictureHeader.read(cleaned)).contains(new PictureHeader(ImageFormat.WEBP, 1, 1));
  }

  @Test
  void damagedFile_isToldApart() {
    byte[] jpeg =
        insert(
            TestPictures.picture("jpg", 40, 30),
            2,
            new byte[] {(byte) 0xFF, (byte) 0xE1, (byte) 0xFF, (byte) 0xFF});
    byte[] png = TestPictures.picture("png", 40, 30);
    png[8] = (byte) 0xFF;
    byte[] webp = TestPictures.WEBP.clone();
    webp[18] = 1;

    assertThat(PictureMetadata.without(ImageFormat.JPEG, Arrays.copyOf(jpeg, 300))).isEmpty();
    assertThat(PictureMetadata.without(ImageFormat.PNG, png)).isEmpty();
    assertThat(PictureMetadata.without(ImageFormat.WEBP, webp)).isEmpty();
  }

  /** A big-endian TIFF with an orientation and a place. */
  private static byte[] exifWithPlace(int orientation) {
    ByteBuffer tiff = ByteBuffer.allocate(80);
    tiff.putShort((short) 0x4D4D).putShort((short) 42).putInt(8);
    tiff.putShort((short) 2);
    tiff.putShort((short) 0x0112).putShort((short) 3).putInt(1);
    tiff.putShort((short) orientation).putShort((short) 0);
    tiff.putShort((short) 0x8825).putShort((short) 4).putInt(1).putInt(38);
    tiff.putInt(0);
    tiff.putShort((short) 1);
    tiff.putShort((short) 1).putShort((short) 2).putInt(2).put(new byte[] {'N', 0, 0, 0});
    tiff.putInt(0);
    return tiff.array();
  }

  private static byte[] cleaned(ImageFormat format, byte[] file) {
    List<ByteBuffer> parts = PictureMetadata.without(format, file).orElseThrow();
    ByteBuffer whole = ByteBuffer.allocate(parts.stream().mapToInt(ByteBuffer::remaining).sum());
    parts.forEach(whole::put);
    return whole.array();
  }

  private static Metadata read(byte[] file) throws Exception {
    return ImageMetadataReader.readMetadata(new ByteArrayInputStream(file));
  }

  private static void assertSamePicture(byte[] expected, byte[] actual) throws Exception {
    var before = ImageIO.read(new ByteArrayInputStream(expected));
    var after = ImageIO.read(new ByteArrayInputStream(actual));
    int width = before.getWidth();
    int height = before.getHeight();
    assertThat(after.getRGB(0, 0, width, height, null, 0, width))
        .isEqualTo(before.getRGB(0, 0, width, height, null, 0, width));
  }

  private static byte[] segment(int marker, String name, byte[] content) {
    byte[] start = name.getBytes(StandardCharsets.US_ASCII);
    return ByteBuffer.allocate(4 + start.length + content.length)
        .put((byte) 0xFF)
        .put((byte) marker)
        .putShort((short) (2 + start.length + content.length))
        .put(start)
        .put(content)
        .array();
  }

  private static byte[] chunk(String name, byte[] content) {
    byte[] named = concat(name.getBytes(StandardCharsets.US_ASCII), content);
    CRC32 check = new CRC32();
    check.update(named);
    return ByteBuffer.allocate(8 + named.length)
        .putInt(content.length)
        .put(named)
        .putInt((int) check.getValue())
        .array();
  }

  private static byte[] riffChunk(String name, byte[] content) {
    return ByteBuffer.allocate(8 + content.length + (content.length & 1))
        .order(ByteOrder.LITTLE_ENDIAN)
        .put(name.getBytes(StandardCharsets.US_ASCII))
        .putInt(content.length)
        .put(content)
        .array();
  }

  private static byte[] webp(byte[] chunks) {
    return ByteBuffer.allocate(12 + chunks.length)
        .order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".getBytes(StandardCharsets.US_ASCII))
        .putInt(4 + chunks.length)
        .put("WEBP".getBytes(StandardCharsets.US_ASCII))
        .put(chunks)
        .array();
  }

  private static byte[] insert(byte[] file, int at, byte[]... parts) {
    return concat(
        Arrays.copyOf(file, at), concat(parts), Arrays.copyOfRange(file, at, file.length));
  }

  private static byte[] concat(byte[]... parts) {
    ByteArrayOutputStream whole = new ByteArrayOutputStream();
    for (byte[] part : parts) {
      whole.writeBytes(part);
    }
    return whole.toByteArray();
  }

  private static boolean contains(byte[] file, byte[] part) {
    return new String(file, StandardCharsets.ISO_8859_1)
        .contains(new String(part, StandardCharsets.ISO_8859_1));
  }
}
