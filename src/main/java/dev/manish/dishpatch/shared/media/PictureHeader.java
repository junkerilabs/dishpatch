package dev.manish.dishpatch.shared.media;

import com.drew.imaging.FileType;
import com.drew.imaging.FileTypeDetector;
import com.drew.imaging.ImageMetadataReader;
import com.drew.imaging.ImageProcessingException;
import com.drew.metadata.Directory;
import com.drew.metadata.Metadata;
import com.drew.metadata.jpeg.JpegDirectory;
import com.drew.metadata.png.PngDirectory;
import com.drew.metadata.webp.WebpDirectory;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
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

  /**
   * Reads a file's header.
   *
   * @param file the file
   * @return the header, or empty when the file is not a picture of an allowed format
   */
  static Optional<PictureHeader> read(byte[] file) {
    try {
      FileType type =
          FileTypeDetector.detectFileType(new BufferedInputStream(new ByteArrayInputStream(file)));
      return switch (type) {
        case Jpeg ->
            header(
                ImageFormat.JPEG,
                metadata(file).getFirstDirectoryOfType(JpegDirectory.class),
                JpegDirectory.TAG_IMAGE_WIDTH,
                JpegDirectory.TAG_IMAGE_HEIGHT);
        case Png ->
            header(
                ImageFormat.PNG,
                metadata(file).getFirstDirectoryOfType(PngDirectory.class),
                PngDirectory.TAG_IMAGE_WIDTH,
                PngDirectory.TAG_IMAGE_HEIGHT);
        case WebP ->
            header(
                ImageFormat.WEBP,
                metadata(file).getFirstDirectoryOfType(WebpDirectory.class),
                WebpDirectory.TAG_IMAGE_WIDTH,
                WebpDirectory.TAG_IMAGE_HEIGHT);
        default -> Optional.empty();
      };
    } catch (ImageProcessingException | IOException e) {
      // The file is damaged: the caller refuses it like any other file that is not a picture.
      return Optional.empty();
    }
  }

  private static Metadata metadata(byte[] file) throws ImageProcessingException, IOException {
    return ImageMetadataReader.readMetadata(new ByteArrayInputStream(file), file.length);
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
