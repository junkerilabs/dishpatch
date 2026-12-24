package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.SiteDesigns.PublishedDesign;
import dev.manish.dishpatch.platform.application.SitePreviews.Preview;
import dev.manish.dishpatch.platform.domain.SiteContent;
import dev.manish.dishpatch.platform.domain.SiteLook;
import java.time.Instant;

/**
 * The design the storefront shows.
 *
 * @param look the look
 * @param content the home page content, with only the sections that are switched on
 * @param publishedAt when the content was published; left out before the first time and in a
 *     preview
 */
public record SiteDesignResponse(SiteLook look, SiteContent content, Instant publishedAt) {

  static SiteDesignResponse of(PublishedDesign design) {
    return new SiteDesignResponse(
        design.look(), design.content(), design.publishedAt().orElse(null));
  }

  static SiteDesignResponse of(Preview preview) {
    return new SiteDesignResponse(preview.look(), preview.content(), null);
  }
}
