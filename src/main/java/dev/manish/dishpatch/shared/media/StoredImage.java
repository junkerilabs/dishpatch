package dev.manish.dishpatch.shared.media;

/**
 * An image Cloudinary holds, as its Admin API describes it.
 *
 * @param publicId the image's id, which starts with its folder
 * @param url the {@code https} address it is served at
 * @param format the format Cloudinary detected from the file itself, such as {@code png}
 * @param bytes the file size
 * @param width the width in pixels
 * @param height the height in pixels
 */
public record StoredImage(
    String publicId, String url, String format, long bytes, int width, int height) {}
