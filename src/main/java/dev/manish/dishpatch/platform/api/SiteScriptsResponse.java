package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.SiteScripts.RevisionView;
import dev.manish.dishpatch.platform.application.SiteScripts.ScriptView;
import dev.manish.dishpatch.platform.application.SiteScripts.ScriptsView;
import dev.manish.dishpatch.platform.domain.SiteScript;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A website's custom scripts as operators see them.
 *
 * @param scripts the scripts, oldest first
 */
public record SiteScriptsResponse(List<Script> scripts) {

  static SiteScriptsResponse of(ScriptsView view) {
    return new SiteScriptsResponse(view.scripts().stream().map(Script::of).toList());
  }

  /**
   * One script.
   *
   * @param id its id
   * @param name what operators and the owner know it by
   * @param purpose what it is for
   * @param code the HTML its provider gives
   * @param orderCode the code for a placed order; left out when there is none
   * @param placement where in the page it loads
   * @param pages the pages it loads on
   * @param extraSources the addresses the operator added
   * @param sources every origin the site's content security policy has to allow for it
   * @param enabled whether it is on
   * @param changedAt when it was last saved or switched off
   * @param changedBy who did; left out for a deleted account
   */
  @Schema(name = "ManagedSiteScript")
  public record Script(
      UUID id,
      String name,
      String purpose,
      String code,
      String orderCode,
      SiteScript.Placement placement,
      List<SiteScript.Page> pages,
      List<String> extraSources,
      List<String> sources,
      boolean enabled,
      Instant changedAt,
      String changedBy) {

    private static Script of(ScriptView view) {
      SiteScript script = view.script();
      return new Script(
          script.id(),
          script.name(),
          script.purpose(),
          script.code(),
          script.orderCode(),
          script.placement(),
          script.pages(),
          script.extraSources(),
          script.sources(),
          script.enabled(),
          script.changedAt(),
          view.changedByName().orElse(null));
    }
  }

  /**
   * A script as it was saved once.
   *
   * @param script the script then
   * @param reason why it was saved
   */
  @Schema(name = "SiteScriptRevision")
  public record Revision(Script script, String reason) {

    static Revision of(RevisionView view) {
      return new Revision(Script.of(view.saved()), view.reason());
    }
  }
}
