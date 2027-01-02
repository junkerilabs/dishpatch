package dev.manish.dishpatch.shared.media;

import com.drew.imaging.ImageProcessingException;
import com.drew.imaging.jpeg.JpegMetadataReader;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.drew.metadata.exif.ExifReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Takes out of a picture what it says about itself beside the picture: where and when a phone took
 * it, with which camera, comments, and the extra pictures some phones put behind the first.
 *
 * <p>The picture's own data is copied as it is, never decoded, so it loses no quality and needs no
 * memory beside the file's. Color profiles stay, and so does which way up a JPEG is shown, which
 * browsers read from the same place as the rest.
 *
 * <p>Written here because no maintained Java library does this for all three formats: Apache
 * Commons Imaging does it for JPEG only and is still an alpha, and the JDK's ImageIO would decode
 * the picture, compress it again and read no WebP.
 */
final class PictureMetadata {

  private static final int MARKER = 0xFF;
  private static final int JPEG_START_OF_SCAN = 0xDA;
  private static final int JPEG_END = 0xD9;
  private static final int JPEG_COMMENT = 0xFE;
  private static final int JPEG_APP0 = 0xE0;
  private static final int JPEG_APP2 = 0xE2;
  private static final int JPEG_APP14 = 0xEE;
  private static final int JPEG_APP15 = 0xEF;

  private static final int PNG_SIGNATURE_LENGTH = 8;

  /** A chunk's length, name and checksum. */
  private static final int PNG_CHUNK_FRAME = 12;

  private static final Set<String> PNG_METADATA = Set.of("eXIf", "tEXt", "zTXt", "iTXt", "tIME");

  private static final int RIFF_HEADER_LENGTH = 12;
  private static final int RIFF_CHUNK_HEADER = 8;
  private static final Set<String> WEBP_METADATA = Set.of("EXIF", "XMP ");

  /** In the first byte of a VP8X chunk: this file has an EXIF chunk, and an XMP chunk. */
  private static final int WEBP_METADATA_FLAGS = 0x08 | 0x04;

  private PictureMetadata() {}

  /**
   * The parts of a picture to keep, in order. They share the file's memory.
   *
   * @param format the picture's format
   * @param file the whole file
   * @return the parts, which together are a picture without the rest, or empty when the file is
   *     damaged
   */
  static Optional<List<ByteBuffer>> without(ImageFormat format, byte[] file) {
    try {
      return Optional.of(
          switch (format) {
            case JPEG -> jpeg(file);
            case PNG -> png(file);
            case WEBP -> webp(file);
          });
    } catch (IndexOutOfBoundsException | IllegalArgumentException damaged) {
      // A length in the file points outside it.
      return Optional.empty();
    }
  }

  private static List<ByteBuffer> jpeg(byte[] file) {
    List<ByteBuffer> kept = new ArrayList<>();
    kept.add(part(file, 0, 2));
    int orientation = orientation(file);
    if (orientation > 1) {
      kept.add(ByteBuffer.wrap(onlyOrientation(orientation)));
    }
    int at = 2;
    while (at < file.length) {
      if (unsigned(file, at) != MARKER) {
        throw new IllegalArgumentException("No marker where one belongs");
      }
      int marker = unsigned(file, at + 1);
      if (marker == MARKER) {
        // Any number of fill bytes may stand before a marker.
        at++;
      } else if (marker == JPEG_END) {
        kept.add(part(file, at, at + 2));
        return kept;
      } else {
        int end = at + 2 + (unsigned(file, at + 2) << 8 | unsigned(file, at + 3));
        if (marker == JPEG_START_OF_SCAN) {
          end = endOfScan(file, end);
        }
        if (end > file.length) {
          throw new IllegalArgumentException("A segment that ends after the file");
        }
        if (isPicture(file, marker, at + 4)) {
          kept.add(part(file, at, end));
        }
        at = end;
      }
    }
    return kept;
  }

  /** Whether a JPEG segment is needed to show the picture. */
  private static boolean isPicture(byte[] file, int marker, int content) {
    return switch (marker) {
      case JPEG_COMMENT -> false;
      case JPEG_APP0 -> startsWith(file, content, "JFIF\0");
      case JPEG_APP2 -> startsWith(file, content, "ICC_PROFILE\0");
      // Adobe's, which says how the colors are stored.
      case JPEG_APP14 -> true;
      default -> marker < JPEG_APP0 || marker > JPEG_APP15;
    };
  }

  /** Where the compressed picture after a scan's header ends: at the next marker that is one. */
  private static int endOfScan(byte[] file, int start) {
    for (int at = start; at + 1 < file.length; at++) {
      if (unsigned(file, at) == MARKER) {
        int next = unsigned(file, at + 1);
        // A zero stands for the value 255 itself, and the eight restart markers belong to the scan.
        if (next != 0 && next != MARKER && (next < 0xD0 || next > 0xD7)) {
          return at;
        }
      }
    }
    // Cut off before its end; browsers show what is there.
    return file.length;
  }

  private static int orientation(byte[] file) {
    try {
      ExifIFD0Directory exif =
          JpegMetadataReader.readMetadata(new ByteArrayInputStream(file), List.of(new ExifReader()))
              .getFirstDirectoryOfType(ExifIFD0Directory.class);
      Integer orientation =
          exif == null ? null : exif.getInteger(ExifIFD0Directory.TAG_ORIENTATION);
      return orientation == null || orientation > 8 ? 1 : orientation;
    } catch (ImageProcessingException | IOException unreadable) {
      return 1;
    }
  }

  /** An EXIF segment that says which way up the picture is shown, and nothing else. */
  private static byte[] onlyOrientation(int orientation) {
    byte[] exif = "Exif\0\0".getBytes(StandardCharsets.US_ASCII);
    // The marker, its length, the name, a TIFF header, and a directory of one entry.
    ByteBuffer segment = ByteBuffer.allocate(2 + 2 + exif.length + 8 + 2 + 12 + 4);
    segment.put((byte) MARKER).put((byte) 0xE1).putShort((short) (segment.capacity() - 2));
    segment.put(exif);
    segment.putShort((short) 0x4D4D).putShort((short) 42).putInt(8);
    segment.putShort((short) 1);
    segment.putShort((short) ExifIFD0Directory.TAG_ORIENTATION).putShort((short) 3).putInt(1);
    segment.putShort((short) orientation).putShort((short) 0);
    segment.putInt(0);
    return segment.array();
  }

  private static List<ByteBuffer> png(byte[] file) {
    List<ByteBuffer> kept = new ArrayList<>();
    kept.add(part(file, 0, PNG_SIGNATURE_LENGTH));
    int at = PNG_SIGNATURE_LENGTH;
    String name = "";
    while (at < file.length && !"IEND".equals(name)) {
      int length = ByteBuffer.wrap(file).getInt(at);
      name = text(file, at + 4);
      int end = Math.addExact(at + PNG_CHUNK_FRAME, requirePositive(length));
      if (!PNG_METADATA.contains(name)) {
        kept.add(part(file, at, end));
      }
      at = end;
    }
    return kept;
  }

  private static List<ByteBuffer> webp(byte[] file) {
    ByteBuffer numbers = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
    int fileEnd = Math.min(file.length, requirePositive(numbers.getInt(4)) + RIFF_CHUNK_HEADER);
    List<ByteBuffer> chunks = new ArrayList<>();
    int at = RIFF_HEADER_LENGTH;
    int bytes = 0;
    while (at + RIFF_CHUNK_HEADER <= fileEnd) {
      String name = text(file, at);
      int length = requirePositive(numbers.getInt(at + 4));
      // A chunk of an odd length is followed by one empty byte, which some writers leave off.
      int end = Math.min(Math.addExact(at + RIFF_CHUNK_HEADER, length + (length & 1)), file.length);
      if (end < at + RIFF_CHUNK_HEADER + length) {
        throw new IllegalArgumentException("A chunk that ends after the file");
      }
      if (!WEBP_METADATA.contains(name)) {
        ByteBuffer chunk = part(file, at, end);
        if ("VP8X".equals(name)) {
          byte[] header = Arrays.copyOfRange(file, at, end);
          header[RIFF_CHUNK_HEADER] &= (byte) ~WEBP_METADATA_FLAGS;
          chunk = ByteBuffer.wrap(header);
        }
        chunks.add(chunk);
        bytes += chunk.remaining();
      }
      at = end;
    }
    byte[] riff = Arrays.copyOf(file, RIFF_HEADER_LENGTH);
    ByteBuffer.wrap(riff).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 4 + bytes);
    chunks.addFirst(ByteBuffer.wrap(riff));
    return chunks;
  }

  private static ByteBuffer part(byte[] file, int from, int to) {
    return ByteBuffer.wrap(file, from, to - from).slice();
  }

  private static int unsigned(byte[] file, int at) {
    return Byte.toUnsignedInt(file[at]);
  }

  private static int requirePositive(int length) {
    if (length < 0) {
      throw new IllegalArgumentException("A length past what a file may have");
    }
    return length;
  }

  private static boolean startsWith(byte[] file, int at, String name) {
    byte[] expected = name.getBytes(StandardCharsets.US_ASCII);
    return at + expected.length <= file.length
        && Arrays.equals(file, at, at + expected.length, expected, 0, expected.length);
  }

  private static String text(byte[] file, int at) {
    return new String(file, at, 4, StandardCharsets.US_ASCII);
  }
}
