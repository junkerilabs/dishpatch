package dev.manish.dishpatch.platform.application;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.safety.Safelist;
import org.jsoup.select.Elements;

/**
 * Cleans the HTML of a block on a restaurant's home page (KAN-345) with jsoup, which keeps only the
 * tags and attributes listed here. Markup, styles and embedded frames stay; scripts, forms, event
 * attributes and {@code javascript:} addresses are not on the list, so they go.
 */
final class SiteHtmlCleaner {

  /** Stands for the restaurant's own site, so a link such as {@code /menu} is read as one to it. */
  private static final String OWN_SITE = "https://site.invalid/";

  private static final String HTTPS = "https";
  private static final Pattern ORIGIN =
      Pattern.compile("(https://[a-z0-9.-]+(:\\d{1,5})?)([/?#].*)?", Pattern.CASE_INSENSITIVE);
  private static final int MOST_PASSES = 5;

  private static final Safelist KEPT =
      Safelist.relaxed()
          .addTags("abbr", "address", "article", "aside", "del", "details", "figcaption")
          .addTags("figure", "footer", "header", "hr", "iframe", "ins", "mark", "nav", "s")
          .addTags("section", "source", "style", "summary", "time", "video")
          .addAttributes(":all", "aria-hidden", "aria-label", "class", "dir", "id", "lang")
          .addAttributes(":all", "role", "style", "title")
          .addAttributes("a", "rel", "target")
          .addAttributes("details", "open")
          .addAttributes("iframe", "allow", "allowfullscreen", "height", "loading")
          .addAttributes("iframe", "referrerpolicy", "src", "width")
          .addAttributes("img", "loading", "sizes", "srcset")
          .addAttributes("source", "media", "src", "type")
          .addAttributes("style", "media")
          .addAttributes("time", "datetime")
          .addAttributes("video", "autoplay", "controls", "height", "loop", "muted")
          .addAttributes("video", "playsinline", "poster", "preload", "src", "width")
          .addProtocols("a", "href", "tel")
          .addProtocols("iframe", "src", HTTPS)
          .addProtocols("source", "src", HTTPS)
          .addProtocols("video", "poster", HTTPS)
          .addProtocols("video", "src", HTTPS)
          .preserveRelativeLinks(true);

  private SiteHtmlCleaner() {}

  /**
   * Cleans one block's HTML. It is cleaned again until nothing changes, because markup that is
   * harmless as first read can turn into something else once it is written out and read again.
   *
   * @param html what the operator typed
   * @return the HTML that may be shown, which is blank when nothing in it may
   */
  static Cleaned clean(String html) {
    String cleaned = html;
    for (int pass = 0; pass < MOST_PASSES; pass++) {
      String again = Jsoup.clean(cleaned, OWN_SITE, KEPT, asWritten());
      if (again.equals(cleaned)) {
        return new Cleaned(cleaned, frameSources(cleaned));
      }
      cleaned = again;
    }
    // Markup that never settles is not something to show.
    return new Cleaned("", List.of());
  }

  private static List<String> frameSources(String html) {
    Elements frames = Jsoup.parseBodyFragment(html, OWN_SITE).select("iframe[src]");
    return frames.eachAttr("abs:src").stream()
        .map(ORIGIN::matcher)
        .filter(Matcher::matches)
        .map(address -> address.group(1).toLowerCase(Locale.ROOT))
        .filter(origin -> !OWN_SITE.startsWith(origin))
        .distinct()
        .sorted()
        .toList();
  }

  private static Document.OutputSettings asWritten() {
    return new Document.OutputSettings().prettyPrint(false);
  }

  /**
   * HTML that may be shown.
   *
   * @param html the HTML
   * @param frameSources the origins of its frames
   */
  record Cleaned(String html, List<String> frameSources) {}
}
