package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.domain.Branding;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * A tenant's new branding and legal links; a missing part clears it.
 *
 * @param logoUrl the logo image, an {@code https} address
 * @param brandColor the main color as {@code #rrggbb}
 * @param termsUrl the terms of service page, an {@code https} address
 * @param privacyUrl the privacy policy page, an {@code https} address
 */
record BrandingRequest(
    @Schema(example = "https://cdn.example.com/logo.png")
        @Size(max = Branding.MAX_URL_LENGTH) @Pattern(regexp = HTTPS) String logoUrl,
    @Schema(example = "#c0392b") @Pattern(regexp = "#[0-9a-fA-F]{6}") String brandColor,
    @Size(max = Branding.MAX_URL_LENGTH) @Pattern(regexp = HTTPS) String termsUrl,
    @Size(max = Branding.MAX_URL_LENGTH) @Pattern(regexp = HTTPS) String privacyUrl) {

  /** An {@code https} address without spaces. */
  static final String HTTPS = "https://\\S+";

  /**
   * The branding to store.
   *
   * @return the branding
   * @throws DomainException with {@code VALIDATION_FAILED} when an address has no host
   */
  Branding toBranding() {
    try {
      return new Branding(logoUrl, brandColor, termsUrl, privacyUrl);
    } catch (IllegalArgumentException e) {
      throw new DomainException(PlatformErrorCode.VALIDATION_FAILED, e.getMessage());
    }
  }
}
