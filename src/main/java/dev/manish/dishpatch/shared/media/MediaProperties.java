package dev.manish.dishpatch.shared.media;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.util.List;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * Image upload settings (KAN-82).
 *
 * @param cloudinaryUrl the account as {@code cloudinary://key:secret@cloud}; holds the API secret,
 *     so it is never logged. Without it uploads answer 503.
 * @param rootFolder the Cloudinary folder every tenant folder sits in
 * @param allowedFormats the image formats an upload may have, as Cloudinary names them
 * @param maxSize the largest upload kept
 * @param maxDimension the most pixels an upload may have in width or height
 * @param cloudinaryTimeout the longest wait for Cloudinary to connect or answer, in whole seconds;
 *     without it a slow Cloudinary would hold the staff member's request for minutes
 */
@Validated
@ConfigurationProperties("dishpatch.media")
public record MediaProperties(
    String cloudinaryUrl,
    @NotNull @Pattern(regexp = "[a-z0-9-]+") @DefaultValue("dishpatch") String rootFolder,
    @NotEmpty @DefaultValue({"jpg", "png", "webp"}) List<String> allowedFormats,
    @NotNull @DefaultValue("5MB") DataSize maxSize,
    @Min(1) @Max(10_000) @DefaultValue("6000") int maxDimension,
    @NotNull @DurationMin(seconds = 1) @DefaultValue("10s") Duration cloudinaryTimeout) {

  /**
   * Whether a Cloudinary account is configured.
   *
   * @return true when uploads can be signed
   */
  public boolean canUpload() {
    return cloudinaryUrl != null && !cloudinaryUrl.isBlank();
  }

  /** Keeps the account secret out of logs. */
  @Override
  public String toString() {
    return "MediaProperties[canUpload=%s, rootFolder=%s, formats=%s, maxSize=%s, timeout=%s]"
        .formatted(canUpload(), rootFolder, allowedFormats, maxSize, cloudinaryTimeout);
  }
}
