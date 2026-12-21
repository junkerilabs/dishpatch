package dev.manish.dishpatch.platform.domain;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * How a tenant's storefront looks and where its legal pages are (KAN-80). Every part is optional.
 *
 * @param logoUrl the logo image, an {@code https} address
 * @param brandColor the main color as {@code #rrggbb}, stored in lower case
 * @param termsUrl the terms of service page, an {@code https} address
 * @param privacyUrl the privacy policy page, an {@code https} address
 */
public record Branding(String logoUrl, String brandColor, String termsUrl, String privacyUrl) {

  /** No branding at all. */
  public static final Branding NONE = new Branding(null, null, null, null);

  /** The longest address kept, as the database allows. */
  public static final int MAX_URL_LENGTH = 2048;

  private static final Pattern COLOR = Pattern.compile("#[0-9a-f]{6}");

  /**
   * Checks each part and lower-cases the color.
   *
   * @throws IllegalArgumentException when an address is not an absolute {@code https} one or the
   *     color is not {@code #rrggbb}
   */
  public Branding {
    logoUrl = httpsOrNull("logoUrl", logoUrl);
    termsUrl = httpsOrNull("termsUrl", termsUrl);
    privacyUrl = httpsOrNull("privacyUrl", privacyUrl);
    if (brandColor != null) {
      brandColor = brandColor.toLowerCase(Locale.ROOT);
      if (!COLOR.matcher(brandColor).matches()) {
        throw new IllegalArgumentException("brandColor must look like #1a2b3c");
      }
    }
  }

  private static String httpsOrNull(String name, String value) {
    if (value == null) {
      return null;
    }
    if (value.length() > MAX_URL_LENGTH || !value.startsWith("https://")) {
      throw new IllegalArgumentException("%s must be an https address".formatted(name));
    }
    URI uri;
    try {
      uri = URI.create(value);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("%s is not a valid address".formatted(name), e);
    }
    if (uri.getHost() == null) {
      throw new IllegalArgumentException("%s has no host".formatted(name));
    }
    return value;
  }
}
