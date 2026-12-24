package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.SitePreviews.PreviewLink;
import java.time.Instant;

/**
 * A private link that opens the storefront with a design that is not live yet.
 *
 * @param token what the storefront sends to {@code GET /api/v1/site-design/previews/{token}}
 * @param expiresAt when it stops working
 */
public record SitePreviewLinkResponse(String token, Instant expiresAt) {

  static SitePreviewLinkResponse of(PreviewLink link) {
    return new SitePreviewLinkResponse(link.token(), link.expiresAt());
  }

  /** Leaves the token out, which opens the draft. */
  @Override
  public String toString() {
    return "SitePreviewLinkResponse[expiresAt=%s]".formatted(expiresAt);
  }
}
