package dev.manish.dishpatch.location.domain;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A button that opens a page of the same site, such as the menu.
 *
 * @param label the words on it
 * @param path the page's path on the restaurant's own site, such as {@code /menu}
 */
public record AnnouncementButton(String label, String path) {

  /**
   * A path on the same site. A second slash or a backslash at the start would make browsers read
   * the rest as another site's address.
   */
  public static final String LOCAL_PATH = "/(?![/\\\\])[^\\s\\\\]*";

  private static final Pattern SAME_SITE = Pattern.compile(LOCAL_PATH);

  /**
   * Checks the path.
   *
   * @throws IllegalArgumentException when the path could lead to another site
   */
  public AnnouncementButton {
    Objects.requireNonNull(label, "label");
    if (path == null || !SAME_SITE.matcher(path).matches()) {
      throw new IllegalArgumentException("A button opens a page of the same site, such as /menu");
    }
  }
}
