package dev.manish.dishpatch.shared.media;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * An uploaded picture to show, for every endpoint that attaches one.
 *
 * @param publicId the {@code publicId} the upload was signed with
 */
public record ImageRequest(@NotBlank @Size(max = 500) String publicId) {}
