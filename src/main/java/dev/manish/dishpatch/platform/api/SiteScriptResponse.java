package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.domain.SiteScript;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

/**
 * A custom script as the storefront loads it.
 *
 * @param id its id
 * @param placement where in the page it loads
 * @param code the HTML its provider gives
 * @param sources the origins it uses
 */
public record SiteScriptResponse(
    UUID id,
    SiteScript.Placement placement,
    String code,
    @Schema(
            description = "The origins it uses, for the page's content security policy",
            example = "[\"https://pixel.example.com\"]")
        List<String> sources) {

  static SiteScriptResponse of(SiteScript script) {
    return new SiteScriptResponse(script.id(), script.placement(), script.code(), script.sources());
  }
}
