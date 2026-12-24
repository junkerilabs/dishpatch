package dev.manish.dishpatch.shared.media;

import java.time.Instant;

/**
 * One signed upload. The browser sends the file itself to {@code uploadUrl} with {@code PUT} and
 * {@code contentType} as its {@code Content-Type}; the store refuses another type or size. The
 * caller then attaches the picture by its {@code publicId}.
 *
 * @param publicId the id the picture gets
 * @param uploadUrl where the browser puts the file
 * @param contentType the {@code Content-Type} header to send
 * @param expiresAt when the upload address stops working
 */
public record UploadTicket(
    String publicId, String uploadUrl, String contentType, Instant expiresAt) {}
