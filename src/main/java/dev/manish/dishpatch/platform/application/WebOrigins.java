package dev.manish.dishpatch.platform.application;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;

/** The other sites a piece of HTML loads from, for a content security policy (KAN-345, KAN-346). */
final class WebOrigins {

  /** Stands for the restaurant's own site, so {@code /menu} and {@code //cdn.example} resolve. */
  static final String OWN_SITE = "https://site.invalid/";

  private static final Pattern ADDRESS =
      Pattern.compile("(https://[a-z0-9.-]+(:\\d{1,5})?)([/?#].*)?", Pattern.CASE_INSENSITIVE);

  private WebOrigins() {}

  /**
   * The origins in the {@code src} of the elements a selector finds.
   *
   * @param html the HTML
   * @param selector which elements, as a CSS selector
   * @return the HTTPS origins, each once and sorted, without the restaurant's own site
   */
  static List<String> of(String html, String selector) {
    return Jsoup.parse(html, OWN_SITE).select(selector).eachAttr("abs:src").stream()
        .map(ADDRESS::matcher)
        .filter(Matcher::matches)
        .map(address -> address.group(1).toLowerCase(Locale.ROOT))
        .filter(origin -> !OWN_SITE.startsWith(origin))
        .distinct()
        .sorted()
        .toList();
  }
}
