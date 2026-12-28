package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.SiteScripts;
import dev.manish.dishpatch.platform.domain.SiteScript;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The restaurant's read-only list of the custom scripts Dishpatch keeps on its website (KAN-347).
 */
@RestController
public class AdminSiteScriptController {

  static final String PATH = AdminSiteDesignController.PATH + "/scripts";

  private final SiteScripts scripts;

  /**
   * Creates the controller.
   *
   * @param scripts the scripts
   */
  public AdminSiteScriptController(SiteScripts scripts) {
    this.scripts = scripts;
  }

  /**
   * The website's scripts, on or off, without their code.
   *
   * @return the scripts, oldest first
   */
  @GetMapping(PATH)
  @PreAuthorize("hasRole('MANAGER')")
  @Operation(
      operationId = "listOwnSiteScripts",
      summary = "List the custom scripts on the restaurant's website, without their code")
  public List<SiteScriptSummary> listOwnSiteScripts() {
    return scripts.all().stream().map(SiteScriptSummary::of).toList();
  }

  /**
   * A script as the restaurant sees it.
   *
   * @param id its id
   * @param name its name
   * @param purpose what it is for
   * @param enabled whether it is on
   */
  public record SiteScriptSummary(UUID id, String name, String purpose, boolean enabled) {

    private static SiteScriptSummary of(SiteScript script) {
      return new SiteScriptSummary(script.id(), script.name(), script.purpose(), script.enabled());
    }
  }
}
