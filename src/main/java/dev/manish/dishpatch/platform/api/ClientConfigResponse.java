package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.ClientConfig;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Map;
import java.util.TreeMap;

/**
 * What the storefront needs to start: public values only, never a secret.
 *
 * @param name the business name
 * @param branding the logo and main color
 * @param legal the legal pages
 * @param features which optional features the storefront can offer
 * @param publicKeys the browser-safe keys, such as {@code mapsBrowserKey} and {@code
 *     turnstileSiteKey}; a key that is not set is left out
 */
record ClientConfigResponse(
    String name,
    Look branding,
    Legal legal,
    Features features,
    @Schema(example = "{\"mapsBrowserKey\": \"browser-key\", \"turnstileSiteKey\": \"site-key\"}")
        Map<String, String> publicKeys) {

  static ClientConfigResponse of(ClientConfig config, boolean customerApp) {
    var branding = config.branding();
    var keys = new TreeMap<>(config.publicKeys());
    return new ClientConfigResponse(
        config.name(),
        new Look(branding.logoUrl(), branding.brandColor()),
        new Legal(branding.termsUrl(), branding.privacyUrl()),
        new Features(
            keys.containsKey("mapsBrowserKey"), keys.containsKey("turnstileSiteKey"), customerApp),
        keys);
  }

  /**
   * The storefront's look.
   *
   * @param logoUrl the logo image, or {@code null}
   * @param brandColor the main color as {@code #rrggbb}, or {@code null}
   */
  @Schema(name = "ClientBranding")
  record Look(String logoUrl, String brandColor) {}

  /**
   * Links to the legal pages.
   *
   * @param termsUrl the terms of service page, or {@code null}
   * @param privacyUrl the privacy policy page, or {@code null}
   */
  @Schema(name = "ClientLegalLinks")
  record Legal(String termsUrl, String privacyUrl) {}

  /**
   * Optional features the storefront can offer.
   *
   * @param maps maps can be shown, because a browser key is set
   * @param botProtection forms that need it must send a Turnstile token
   * @param customerApp the restaurant's own app takes orders; the app sends people to the website
   *     when it does not (KAN-427)
   */
  @Schema(name = "ClientFeatures")
  record Features(boolean maps, boolean botProtection, boolean customerApp) {}
}
