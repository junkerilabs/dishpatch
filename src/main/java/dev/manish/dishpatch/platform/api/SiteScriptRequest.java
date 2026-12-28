package dev.manish.dishpatch.platform.api;

import static dev.manish.dishpatch.shared.validation.PlainText.LINES;
import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import dev.manish.dishpatch.platform.application.SiteScripts.ScriptInput;
import dev.manish.dishpatch.platform.domain.SiteScript;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Optional;

/**
 * A custom script as an operator sends it.
 *
 * @param name what operators and the owner know it by
 * @param purpose what it is for, as the owner reads it
 * @param code the HTML its provider gives
 * @param orderCode a second piece of code for a placed order; left out for none
 * @param placement where in the page it loads
 * @param pages the pages it loads on
 * @param extraSources the addresses it uses that its code does not show; left out for none
 * @param reason why the operator saves it, which is kept with the code
 * @param enabled whether it is on
 */
public record SiteScriptRequest(
    @NotBlank @Size(max = 80) @Pattern(regexp = ONE_LINE) String name,
    @NotBlank @Size(max = 300) @Pattern(regexp = ONE_LINE) String purpose,
    @Schema(
            description = "The HTML its provider gives, such as a script element. Kept as it is",
            example = "<script src=\"https://pixel.example.com/p.js\"></script>")
        @NotBlank @Size(max = MAX_CODE) @Pattern(regexp = LINES) String code,
    @Schema(
            description =
                "Runs once when an order is placed, in a sealed frame that is given the order's"
                    + " number, total and currency only")
        @Size(max = MAX_CODE) @Pattern(regexp = LINES) String orderCode,
    @NotNull SiteScript.Placement placement,
    @NotEmpty @Size(max = 10) List<SiteScript.@NotNull Page> pages,
    @Schema(
            description =
                "Other addresses it loads from or sends to, for the content security policy. Those"
                    + " in a src of its code are found without this",
            example = "[\"https://*.example.com\"]")
        @Size(max = 20) List<@NotNull @Pattern(regexp = SOURCE) String> extraSources,
    @NotBlank @Size(max = 300) @Pattern(regexp = ONE_LINE) String reason,
    @NotNull Boolean enabled) {

  private static final int MAX_CODE = 20_000;

  /** One HTTPS origin, whose first label may be a star, and nothing that could end the policy. */
  private static final String SOURCE =
      "https://(\\*\\.)?[a-z0-9-]{1,63}(\\.[a-z0-9-]{1,63}){1,8}(:[0-9]{1,5})?";

  ScriptInput toInput() {
    return new ScriptInput(
        name.strip(),
        purpose.strip(),
        code,
        Optional.ofNullable(orderCode).filter(text -> !text.isBlank()),
        placement,
        pages,
        extraSources == null ? List.of() : extraSources,
        enabled,
        reason.strip());
  }
}
