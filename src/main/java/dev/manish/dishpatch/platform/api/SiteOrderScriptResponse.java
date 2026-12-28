package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.domain.SiteScript;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

/**
 * The code a custom script runs for a placed order.
 *
 * @param id the script's id
 * @param code the HTML its provider gives
 * @param sources the origins it uses
 */
public record SiteOrderScriptResponse(
    UUID id,
    String code,
    @Schema(
            description = "The origins it uses, for the sealed frame's content security policy",
            example = "[\"https://pixel.example.com\"]")
        List<String> sources) {

  static SiteOrderScriptResponse of(SiteScript script) {
    return new SiteOrderScriptResponse(script.id(), script.orderCode(), script.sources());
  }
}
