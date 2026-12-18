package dev.manish.dishpatch.shared.web;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.jspecify.annotations.Nullable;

/**
 * A request whose body stops being readable once it passes a limit.
 *
 * <p>This catches bodies that declare no length, such as chunked uploads, and bodies that send more
 * than they declared. Reading past the limit throws {@link RequestBodyTooLargeException}.
 */
final class SizeLimitedRequest extends HttpServletRequestWrapper {

  /** The largest body the request may have, in bytes. */
  private final long limitBytes;

  /** The limited stream, created on first use and returned on every later call. */
  private @Nullable SizeLimitedInputStream stream;

  /** The reader over {@link #stream}, when the caller asked for one. */
  private @Nullable BufferedReader reader;

  /**
   * Wraps a request.
   *
   * @param request the request to limit
   * @param limitBytes the largest body it may have, in bytes
   */
  SizeLimitedRequest(HttpServletRequest request, long limitBytes) {
    super(request);
    this.limitBytes = limitBytes;
  }

  @Override
  public ServletInputStream getInputStream() throws IOException {
    if (reader != null) {
      throw new IllegalStateException("getReader() has already been called for this request");
    }
    return limitedStream();
  }

  @Override
  public BufferedReader getReader() throws IOException {
    if (reader == null) {
      if (stream != null) {
        throw new IllegalStateException(
            "getInputStream() has already been called for this request");
      }
      String encoding = getCharacterEncoding();
      Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
      reader = new BufferedReader(new InputStreamReader(limitedStream(), charset));
    }
    return reader;
  }

  /**
   * The limited stream over the container's body stream.
   *
   * @return the stream, the same instance on every call
   * @throws IOException if the container cannot open the body
   */
  private SizeLimitedInputStream limitedStream() throws IOException {
    if (stream == null) {
      stream = new SizeLimitedInputStream(super.getInputStream(), limitBytes);
    }
    return stream;
  }

  /** Counts the bytes read and fails once the count passes the limit. */
  static final class SizeLimitedInputStream extends ServletInputStream {

    /** The container's body stream. */
    private final ServletInputStream body;

    /** The largest body allowed, in bytes. */
    private final long limitBytes;

    /** Bytes read so far. */
    private long count;

    /**
     * Wraps a body stream.
     *
     * @param body the container's body stream
     * @param limitBytes the largest body allowed, in bytes
     */
    SizeLimitedInputStream(ServletInputStream body, long limitBytes) {
      this.body = body;
      this.limitBytes = limitBytes;
    }

    @Override
    public int read() throws IOException {
      int next = body.read();
      if (next != -1) {
        counted(1);
      }
      return next;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      int read = body.read(buffer, offset, length);
      if (read > 0) {
        counted(read);
      }
      return read;
    }

    @Override
    public boolean isFinished() {
      return body.isFinished();
    }

    @Override
    public boolean isReady() {
      return body.isReady();
    }

    @Override
    public void setReadListener(ReadListener listener) {
      body.setReadListener(listener);
    }

    @Override
    public void close() throws IOException {
      body.close();
    }

    /**
     * Adds bytes to the count and fails once it passes the limit.
     *
     * @param bytes bytes just read
     * @throws RequestBodyTooLargeException if the body is now larger than the limit
     */
    private void counted(int bytes) throws RequestBodyTooLargeException {
      count += bytes;
      if (count > limitBytes) {
        throw new RequestBodyTooLargeException(limitBytes);
      }
    }
  }
}
