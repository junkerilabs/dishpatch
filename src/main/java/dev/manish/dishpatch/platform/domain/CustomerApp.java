package dev.manish.dishpatch.platform.domain;

import java.util.List;
import java.util.regex.Pattern;

/**
 * The restaurant's own app as the stores have it (KAN-431). Its website says with this which app
 * belongs to it, and links to it. Every part is public and optional, but the rest needs the id.
 *
 * @param storeId the app's id, the same in both stores, such as {@code com.momohouse.app}
 * @param appleTeamId the ten characters of the Apple team that publishes the iPhone app
 * @param androidCertificates the SHA-256 fingerprints of the keys that sign the Android app
 * @param appStoreUrl its page in the App Store
 * @param playStoreUrl its page in Google Play
 */
public record CustomerApp(
    String storeId,
    String appleTeamId,
    List<String> androidCertificates,
    String appStoreUrl,
    String playStoreUrl) {

  /** No app in any store. */
  public static final CustomerApp NONE = new CustomerApp(null, null, List.of(), null, null);

  /**
   * An id that both stores take: words of small letters and digits with dots between, each starting
   * with a letter.
   */
  public static final String STORE_ID = "[a-z][a-z0-9]*(\\.[a-z][a-z0-9]*)+";

  /** Apple's name for a team. */
  public static final String APPLE_TEAM_ID = "[A-Z0-9]{10}";

  /** A SHA-256 fingerprint as Google Play shows it. */
  public static final String CERTIFICATE = "[0-9A-F]{2}(:[0-9A-F]{2}){31}";

  /** A page in the App Store. */
  public static final String APP_STORE_PAGE = "https://apps\\.apple\\.com/\\S+";

  /** A page in Google Play. */
  public static final String PLAY_STORE_PAGE = "https://play\\.google\\.com/\\S+";

  private static final Pattern FINGERPRINT = Pattern.compile(CERTIFICATE);

  /**
   * Checks what a pattern on the request can't: everything else belongs to an id.
   *
   * @throws IllegalArgumentException when a fingerprint can't be one, or a part comes without an id
   */
  public CustomerApp {
    androidCertificates = List.copyOf(androidCertificates);
    if (storeId == null
        && (appleTeamId != null
            || !androidCertificates.isEmpty()
            || appStoreUrl != null
            || playStoreUrl != null)) {
      throw new IllegalArgumentException("The app needs its storeId first");
    }
    if (!androidCertificates.stream().allMatch(one -> FINGERPRINT.matcher(one).matches())) {
      throw new IllegalArgumentException("androidCertificates must be SHA-256 fingerprints");
    }
  }

  /**
   * What an iPhone knows the app by.
   *
   * @return the team and the id, such as {@code AB12CD34EF.com.momohouse.app}, or {@code null}
   *     before the iPhone app has a team
   */
  public String iosAppId() {
    return appleTeamId == null ? null : appleTeamId + "." + storeId;
  }

  /**
   * What an Android phone knows the app by.
   *
   * @return the id, or {@code null} before the Android app has a key
   */
  public String androidPackage() {
    return androidCertificates.isEmpty() ? null : storeId;
  }
}
