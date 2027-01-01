package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.ClientConfig;
import dev.manish.dishpatch.platform.domain.CustomerApp;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What the storefront needs to start: public values only, never a secret.
 *
 * @param name the business name
 * @param branding the logo and main color
 * @param legal the legal pages
 * @param features which optional features the storefront can offer
 * @param app the restaurant's own app, left out while nothing is known of it
 * @param publicKeys the browser-safe keys, such as {@code mapsBrowserKey} and {@code
 *     turnstileSiteKey}; a key that is not set is left out
 */
record ClientConfigResponse(
    String name,
    Look branding,
    Legal legal,
    Features features,
    App app,
    @Schema(example = "{\"mapsBrowserKey\": \"browser-key\", \"turnstileSiteKey\": \"site-key\"}")
        Map<String, String> publicKeys) {

  static ClientConfigResponse of(ClientConfig config, boolean customerApp, String oldestApp) {
    var branding = config.branding();
    var keys = new TreeMap<>(config.publicKeys());
    return new ClientConfigResponse(
        config.name(),
        new Look(branding.logoUrl(), branding.brandColor()),
        new Legal(branding.termsUrl(), branding.privacyUrl()),
        new Features(
            keys.containsKey("mapsBrowserKey"), keys.containsKey("turnstileSiteKey"), customerApp),
        App.of(config.app(), oldestApp),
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

  /**
   * The restaurant's own app (KAN-430, KAN-431).
   *
   * @param oldestVersion the oldest version that still works; an older one asks for an update
   * @param iosAppId Apple's team id and the app's id, for the file that Apple reads
   * @param androidPackage the app's id at Google, for the file that Google reads
   * @param androidCertificates the fingerprints of the keys that sign the Android app
   * @param appStoreUrl its page in the App Store
   * @param playStoreUrl its page in Google Play
   */
  @Schema(name = "ClientApp")
  record App(
      @Schema(example = "1.4.0") String oldestVersion,
      String iosAppId,
      String androidPackage,
      List<String> androidCertificates,
      String appStoreUrl,
      String playStoreUrl) {

    private static final App NOTHING = new App(null, null, null, List.of(), null, null);

    static App of(CustomerApp app, String oldestVersion) {
      App shown =
          new App(
              oldestVersion,
              app.iosAppId(),
              app.androidPackage(),
              app.androidCertificates(),
              app.appStoreUrl(),
              app.playStoreUrl());
      return shown.equals(NOTHING) ? null : shown;
    }
  }
}
