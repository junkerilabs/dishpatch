package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.domain.Branding;

/**
 * A tenant's branding and legal links; parts not set are {@code null}.
 *
 * @param logoUrl the logo image
 * @param brandColor the main color as {@code #rrggbb}
 * @param termsUrl the terms of service page
 * @param privacyUrl the privacy policy page
 */
record BrandingResponse(String logoUrl, String brandColor, String termsUrl, String privacyUrl) {

  static BrandingResponse of(Branding branding) {
    return new BrandingResponse(
        branding.logoUrl(), branding.brandColor(), branding.termsUrl(), branding.privacyUrl());
  }
}
