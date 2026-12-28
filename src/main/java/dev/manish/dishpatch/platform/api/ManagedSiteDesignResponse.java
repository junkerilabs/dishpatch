package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.SiteDesigns.DesignView;
import dev.manish.dishpatch.platform.domain.SiteContent;
import dev.manish.dishpatch.platform.domain.SiteHtmlBlock;
import dev.manish.dishpatch.platform.domain.SiteLook;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A website design as staff and operators see it.
 *
 * @param look the look, set by Dishpatch and live at once
 * @param draft the content the owner is working on
 * @param published the content visitors see
 * @param htmlBlocks the HTML blocks operators added, whether they show or not
 * @param unpublishedChanges whether the draft differs from what visitors see
 * @param publishedAt when content was last published; left out before the first time
 * @param lastChange the last change of any kind; left out for a design nobody changed yet
 */
public record ManagedSiteDesignResponse(
    SiteLook look,
    SiteContent draft,
    SiteContent published,
    List<HtmlBlock> htmlBlocks,
    boolean unpublishedChanges,
    Instant publishedAt,
    LastChange lastChange) {

  /**
   * Who changed the design last.
   *
   * @param at when
   * @param byOperator whether it was Dishpatch rather than the restaurant's own staff
   * @param name who; left out for a deleted account, and for an operator when the restaurant asks
   */
  @Schema(name = "SiteDesignLastChange")
  public record LastChange(Instant at, boolean byOperator, String name) {}

  /**
   * An HTML block on the home page.
   *
   * @param id the id a section names in {@code blockId}
   * @param name what operators and the owner know it by
   * @param width how wide it is drawn
   * @param html the HTML as cleaned; only operators, who may change it, are sent it
   */
  @Schema(name = "ManagedSiteHtmlBlock")
  public record HtmlBlock(UUID id, String name, SiteHtmlBlock.Width width, String html) {}

  /**
   * For the restaurant's own staff, who are told that Dishpatch made a change but not who, and see
   * an HTML block's name but not its code.
   */
  static ManagedSiteDesignResponse forStaff(DesignView design) {
    return of(design, false);
  }

  static ManagedSiteDesignResponse forOperators(DesignView design) {
    return of(design, true);
  }

  private static ManagedSiteDesignResponse of(DesignView design, boolean forOperators) {
    return new ManagedSiteDesignResponse(
        design.look(),
        design.draft(),
        design.published(),
        design.htmlBlocks().stream()
            .map(block ->
                new HtmlBlock(
                    block.id(), block.name(), block.width(), forOperators ? block.html() : null))
            .toList(),
        design.hasUnpublishedChanges(),
        design.publishedAt().orElse(null),
        design
            .lastChange()
            .map(change ->
                new LastChange(
                    change.at(),
                    change.operator(),
                    change.operator() && !forOperators
                        ? null
                        : design.lastChangeName().orElse(null)))
            .orElse(null));
  }
}
