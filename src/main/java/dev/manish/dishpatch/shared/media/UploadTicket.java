package dev.manish.dishpatch.shared.media;

/**
 * Signed parameters for one direct upload to Cloudinary. The browser posts the file with exactly
 * these fields to {@link #uploadUrl}; Cloudinary refuses any change to them.
 *
 * @param uploadUrl where the browser posts the file
 * @param apiKey the account's public API key
 * @param timestamp the signing time in epoch seconds; Cloudinary accepts it for an hour
 * @param signature the signature over the folder, formats and timestamp
 * @param folder the folder the upload must land in
 * @param allowedFormats the formats Cloudinary accepts, comma separated
 */
public record UploadTicket(
    String uploadUrl,
    String apiKey,
    long timestamp,
    String signature,
    String folder,
    String allowedFormats) {}
