package dev.manish.dishpatch.shared.paging;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * The position after the last item of a page in a keyset-paged list.
 *
 * <p>It holds the sort key values of that item, such as its creation time and id, in sort order.
 * The next page starts after the row with those values. Clients see only the encoded form, which is
 * opaque to them; the encoding is versioned so it can change without breaking cursors already
 * handed out.
 *
 * <p>A cursor is not a secret and is not signed. Whatever it holds is only a starting point for a
 * query that still applies the caller's tenant and permissions.
 *
 * @param values the sort key values of the last item, in sort order
 */
public record Cursor(List<String> values) {

  /** The most values a cursor holds; a sort longer than this is not supported. */
  public static final int MAX_VALUES = 8;

  /** The longest encoded cursor accepted, which bounds the work done on untrusted input. */
  public static final int MAX_ENCODED_LENGTH = 1024;

  private static final byte VERSION = 1;
  private static final String PARAMETER = "cursor";

  /**
   * Checks the values.
   *
   * @throws IllegalArgumentException if there are no values, too many, or a null value
   */
  public Cursor {
    if (values.isEmpty() || values.size() > MAX_VALUES) {
      throw new IllegalArgumentException("a cursor holds 1 to " + MAX_VALUES + " values");
    }
    values = List.copyOf(values);
  }

  /**
   * Creates a cursor from sort key values.
   *
   * @param values the sort key values of the last item, in sort order
   * @return the cursor
   */
  public static Cursor of(String... values) {
    return new Cursor(List.of(values));
  }

  /**
   * The value at a position in the sort.
   *
   * @param index the zero-based position
   * @return the value
   */
  public String value(int index) {
    return values.get(index);
  }

  /**
   * Encodes the cursor for a response.
   *
   * @return the opaque, URL-safe form
   */
  public String encode() {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (DataOutputStream out = new DataOutputStream(bytes)) {
      out.writeByte(VERSION);
      out.writeByte(values.size());
      for (String value : values) {
        out.writeUTF(value);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Writing to memory failed", e);
    }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes.toByteArray());
  }

  /**
   * Decodes a cursor that a client sent back.
   *
   * @param encoded the opaque form from an earlier response
   * @return the cursor
   * @throws InvalidPageRequestException if the text is not a cursor this application issued
   */
  public static Cursor decode(String encoded) {
    if (encoded.isEmpty() || encoded.length() > MAX_ENCODED_LENGTH) {
      throw new InvalidPageRequestException(PARAMETER, "not a valid cursor");
    }
    try (DataInputStream in =
        new DataInputStream(new ByteArrayInputStream(Base64.getUrlDecoder().decode(encoded)))) {
      if (in.readByte() != VERSION) {
        throw new InvalidPageRequestException(PARAMETER, "not a valid cursor");
      }
      int count = in.readUnsignedByte();
      if (count == 0 || count > MAX_VALUES) {
        throw new InvalidPageRequestException(PARAMETER, "not a valid cursor");
      }
      List<String> values = new ArrayList<>(count);
      for (int i = 0; i < count; i++) {
        values.add(in.readUTF());
      }
      if (in.available() > 0) {
        throw new InvalidPageRequestException(PARAMETER, "not a valid cursor");
      }
      return new Cursor(values);
    } catch (IllegalArgumentException | IOException e) {
      throw new InvalidPageRequestException(PARAMETER, "not a valid cursor");
    }
  }
}
