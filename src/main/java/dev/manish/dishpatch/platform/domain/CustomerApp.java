package dev.manish.dishpatch.platform.domain;

import java.util.List;
import java.util.regex.Pattern;

/**
 * The restaurant's own app as the stores have it (KAN-431). Its website says with this which app
 * belongs to it, and links to it. Every part is public and optional.
 *
 * @param iosAppId Apple's team id and the app's id, such as {@code AB12CD34EF.com.momohouse.app}
 * @param androidPackage the app's id at Google, such as {@code com.momohouse.app}
 * @param androidCertificates the SHA-256 fingerprints of the keys that sign the Android app
 * @param appStoreUrl its page in the App Store
 * @param playStoreUrl its page in Google Play
 */
public record CustomerApp(
    String iosAppId,
    String androidPackage,
    List<String> androidCertificates,
    String appStoreUrl,
    String playStoreUrl) {

  /** No app in any store. */
  public static final CustomerApp NONE = new CustomerApp(null, null, List.of(), null, null);

  /** Apple's id of an app: the team's ten characters, a dot and the app's own id. */
  public static final String IOS_APP_ID = "[A-Z0-9]{10}\\.[A-Za-z0-9.-]{1,155}";

  /** Google's id of an app. */
  public static final String ANDROID_PACKAGE = "[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+";

  /** A SHA-256 fingerprint as Google Play shows it. */
  public static final String CERTIFICATE = "[0-9A-F]{2}(:[0-9A-F]{2}){31}";

  /** A page in the App Store. */
  public static final String APP_STORE_PAGE = "https://apps\\.apple\\.com/\\S+";

  /** A page in Google Play. */
  public static final String PLAY_STORE_PAGE = "https://play\\.google\\.com/\\S+";

  private static final Pattern FINGERPRINT = Pattern.compile(CERTIFICATE);

  /**
   * Checks what a pattern on the request can't: fingerprints belong to an Android app.
   *
   * @throws IllegalArgumentException when a fingerprint can't be one, or comes without a package
   */
  public CustomerApp {
    androidCertificates = List.copyOf(androidCertificates);
    if (androidPackage == null && !androidCertificates.isEmpty()) {
      throw new IllegalArgumentException("androidCertificates need an androidPackage");
    }
    if (!androidCertificates.stream().allMatch(one -> FINGERPRINT.matcher(one).matches())) {
      throw new IllegalArgumentException("androidCertificates must be SHA-256 fingerprints");
    }
  }
}
