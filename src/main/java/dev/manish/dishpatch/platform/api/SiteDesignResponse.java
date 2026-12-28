package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.SiteDesigns.PublishedDesign;
import dev.manish.dishpatch.platform.application.SitePreviews.Preview;
import dev.manish.dishpatch.platform.domain.SiteContent;
import dev.manish.dishpatch.platform.domain.SiteLook;
import java.time.Instant;
import java.util.List;

/**
 * The design the storefront shows.
 *
 * @param look the look
 * @param content the home page content, with only the sections that are switched on
 * @param htmlBlocks the HTML of the blocks that show, which sections name in {@code blockId}
 * @param publishedAt when the content was published; left out before the first time and in a
 *     preview
 */
public record SiteDesignResponse(
    SiteLook look,
    SiteContent content,
    List<SiteHtmlBlockResponse> htmlBlocks,
    Instant publishedAt) {

  static SiteDesignResponse of(PublishedDesign design) {
    return new SiteDesignResponse(
        design.look(),
        design.content(),
        design.htmlBlocks().stream().map(SiteHtmlBlockResponse::of).toList(),
        design.publishedAt().orElse(null));
  }

  static SiteDesignResponse of(Preview preview) {
    return new SiteDesignResponse(
        preview.look(),
        preview.content(),
        preview.htmlBlocks().stream().map(SiteHtmlBlockResponse::of).toList(),
        null);
  }
}
