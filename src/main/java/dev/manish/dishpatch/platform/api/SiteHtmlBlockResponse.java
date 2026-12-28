package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.domain.SiteHtmlBlock;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

/**
 * An HTML block as the storefront draws it.
 *
 * @param id the id a section names in {@code blockId}
 * @param width how wide it is drawn
 * @param html the HTML, cleaned by the server
 * @param frameSources the origins of the frames in it, for the page's content security policy
 */
public record SiteHtmlBlockResponse(
    UUID id,
    SiteHtmlBlock.Width width,
    @Schema(description = "Cleaned by the server: no scripts, forms or event attributes")
        String html,
    @Schema(
            description = "The origins of its frames, for the page's content security policy",
            example = "[\"https://www.youtube.com\"]")
        List<String> frameSources) {

  static SiteHtmlBlockResponse of(SiteHtmlBlock block) {
    return new SiteHtmlBlockResponse(block.id(), block.width(), block.html(), block.frameSources());
  }
}
