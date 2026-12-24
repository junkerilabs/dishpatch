package dev.manish.dishpatch.shared.media;

/**
 * A picture the store holds, as its own bytes describe it.
 *
 * @param publicId the picture's id, which starts with its folder
 * @param url the {@code https} address it is served at
 * @param contentType the type read from the file, such as {@code image/png}; empty when the file is
 *     not a picture or is too large to read
 * @param bytes the file size
 * @param width the width in pixels, or 0 when unknown
 * @param height the height in pixels, or 0 when unknown
 */
public record StoredImage(
    String publicId, String url, String contentType, long bytes, int width, int height) {}
