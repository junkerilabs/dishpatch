package dev.manish.dishpatch.shared.media;

import com.drew.imaging.FileType;
import com.drew.imaging.FileTypeDetector;
import com.drew.imaging.ImageProcessingException;
import com.drew.imaging.jpeg.JpegMetadataReader;
import com.drew.imaging.png.PngHeader;
import com.drew.metadata.Directory;
import com.drew.metadata.Metadata;
import com.drew.metadata.jpeg.JpegDirectory;
import com.drew.metadata.jpeg.JpegReader;
import com.drew.metadata.webp.WebpDirectory;
import com.drew.metadata.webp.WebpRiffHandler;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * A picture's type and size, read from the start of the file and never from what the uploader said
 * about it. The picture is not decoded, so a small file that would unpack to a huge one costs
 * nothing.
 *
 * @param format the format
 * @param width the width in pixels
 * @param height the height in pixels
 */
record PictureHeader(ImageFormat format, int width, int height) {

  /** The 8-byte signature, then the first chunk's length and name; its content is the header. */
  private static final int PNG_HEADER_START = 16;

  private static final int PNG_HEADER_LENGTH = 13;

  /** The RIFF header, then the first chunk's name and length. */
  private static final int WEBP_CHUNK_START = 20;

  /** Enough of any first WebP chunk to hold the picture's size. */
  private static final int WEBP_SIZE_LENGTH = 10;

  /**
   * Reads a file's header. Only the part that holds the size is parsed; embedded profiles, previews
   * and texts are skipped (KAN-332).
   *
   * @param start the start of the file, or all of it
   * @return the header, or empty when the file is not a picture of an allowed format or its size
   *     comes later than this
   */
  static Optional<PictureHeader> read(byte[] start) {
    try {
      FileType type =
          FileTypeDetector.detectFileType(new BufferedInputStream(new ByteArrayInputStream(start)));
      return switch (type) {
        case Jpeg ->
            header(
                ImageFormat.JPEG,
                JpegMetadataReader.readMetadata(
                        new ByteArrayInputStream(start), List.of(new JpegReader()))
                    .getFirstDirectoryOfType(JpegDirectory.class),
                JpegDirectory.TAG_IMAGE_WIDTH,
                JpegDirectory.TAG_IMAGE_HEIGHT);
        case Png -> png(start);
        case WebP -> webp(start);
        default -> Optional.empty();
      };
    } catch (ImageProcessingException | IOException e) {
      // The file is damaged: the caller refuses it like any other file that is not a picture.
      return Optional.empty();
    }
  }

  /** The PNG standard puts the header chunk, of a fixed length, first. */
  private static Optional<PictureHeader> png(byte[] start) throws ImageProcessingException {
    if (start.length < PNG_HEADER_START + PNG_HEADER_LENGTH
        || !"IHDR".equals(text(start, PNG_HEADER_START - 4))) {
      return Optional.empty();
    }
    PngHeader header =
        new PngHeader(
            Arrays.copyOfRange(start, PNG_HEADER_START, PNG_HEADER_START + PNG_HEADER_LENGTH));
    return Optional.of(
        new PictureHeader(ImageFormat.PNG, header.getImageWidth(), header.getImageHeight()));
  }

  /** The first chunk of a WebP file, whichever kind it is, starts with the picture's size. */
  private static Optional<PictureHeader> webp(byte[] start) {
    if (start.length < WEBP_CHUNK_START + WEBP_SIZE_LENGTH) {
      return Optional.empty();
    }
    Metadata metadata = new Metadata();
    new WebpRiffHandler(metadata)
        .processChunk(
            text(start, WEBP_CHUNK_START - 8),
            Arrays.copyOfRange(start, WEBP_CHUNK_START, WEBP_CHUNK_START + WEBP_SIZE_LENGTH));
    return header(
        ImageFormat.WEBP,
        metadata.getFirstDirectoryOfType(WebpDirectory.class),
        WebpDirectory.TAG_IMAGE_WIDTH,
        WebpDirectory.TAG_IMAGE_HEIGHT);
  }

  /** The four letters that name a chunk. */
  private static String text(byte[] start, int offset) {
    return new String(start, offset, 4, StandardCharsets.US_ASCII);
  }

  private static Optional<PictureHeader> header(
      ImageFormat format, Directory directory, int widthTag, int heightTag) {
    if (directory == null) {
      return Optional.empty();
    }
    Integer width = directory.getInteger(widthTag);
    Integer height = directory.getInteger(heightTag);
    return width == null || height == null
        ? Optional.empty()
        : Optional.of(new PictureHeader(format, width, height));
  }
}
