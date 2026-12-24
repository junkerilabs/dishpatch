package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.SiteDesigns.DesignView;
import dev.manish.dishpatch.platform.domain.SiteContent;
import dev.manish.dishpatch.platform.domain.SiteLook;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/**
 * A website design as staff and operators see it.
 *
 * @param look the look, set by Dishpatch and live at once
 * @param draft the content the owner is working on
 * @param published the content visitors see
 * @param unpublishedChanges whether the draft differs from what visitors see
 * @param publishedAt when content was last published; left out before the first time
 * @param lastChange the last change of any kind; left out for a design nobody changed yet
 */
public record ManagedSiteDesignResponse(
    SiteLook look,
    SiteContent draft,
    SiteContent published,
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

  /** For the restaurant's own staff, who are told that Dishpatch made a change but not who. */
  static ManagedSiteDesignResponse forStaff(DesignView design) {
    return of(design, false);
  }

  static ManagedSiteDesignResponse forOperators(DesignView design) {
    return of(design, true);
  }

  private static ManagedSiteDesignResponse of(DesignView design, boolean nameOperators) {
    return new ManagedSiteDesignResponse(
        design.look(),
        design.draft(),
        design.published(),
        design.hasUnpublishedChanges(),
        design.publishedAt().orElse(null),
        design
            .lastChange()
            .map(change ->
                new LastChange(
                    change.at(),
                    change.operator(),
                    change.operator() && !nameOperators
                        ? null
                        : design.lastChangeName().orElse(null)))
            .orElse(null));
  }
}
