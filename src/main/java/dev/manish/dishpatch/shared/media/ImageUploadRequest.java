package dev.manish.dishpatch.shared.media;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * The file a browser is about to upload, for every endpoint that signs one.
 *
 * @param contentType the file's type: {@code image/jpeg}, {@code image/png} or {@code image/webp}
 * @param bytes the file's exact size
 */
public record ImageUploadRequest(
    @Schema(example = "image/jpeg") @NotBlank @Size(max = 100) String contentType,
    @Schema(example = "482113") @NotNull @Positive Long bytes) {}
