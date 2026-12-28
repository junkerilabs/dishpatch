package dev.manish.dishpatch.platform.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A piece of HTML a platform operator puts among the home page's sections (KAN-345). The draft and
 * the published page point at it by id, so an operator's edit is live at once.
 *
 * @param id its id, which a section of type {@code HTML_BLOCK} names
 * @param name what operators and the owner know it by; visitors never see it
 * @param width how wide it is drawn
 * @param html the HTML, already cleaned
 * @param frameSources the origins of the frames in it, for the site's content security policy
 */
public record SiteHtmlBlock(
    UUID id, String name, Width width, String html, List<String> frameSources) {

  /** Checks the parts are present. */
  public SiteHtmlBlock {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(width, "width");
    Objects.requireNonNull(html, "html");
    frameSources = List.copyOf(frameSources);
  }

  /** How wide a block is drawn. */
  @Schema(name = "SiteHtmlBlockWidth", enumAsRef = true)
  public enum Width {
    /** As wide as the page's column, like the other sections. */
    PAGE_COLUMN,
    /** From one edge of the window to the other. */
    EDGE_TO_EDGE
  }
}
