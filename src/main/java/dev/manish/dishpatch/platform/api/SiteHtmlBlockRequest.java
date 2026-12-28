package dev.manish.dishpatch.platform.api;

import static dev.manish.dishpatch.shared.validation.PlainText.LINES;
import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import dev.manish.dishpatch.platform.domain.SiteHtmlBlock;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * An HTML block as an operator sends it.
 *
 * @param name what operators and the owner know it by
 * @param html the HTML; scripts, forms and event attributes are removed from it
 * @param width how wide it is drawn
 */
public record SiteHtmlBlockRequest(
    @Schema(example = "Newsletter sign-up")
        @NotBlank @Size(max = 80) @Pattern(regexp = ONE_LINE) String name,
    @Schema(
            description = "Scripts, forms and event attributes are removed before it is saved",
            example = "<h2>Join our list</h2>")
        @NotBlank @Size(max = 50_000) @Pattern(regexp = LINES) String html,
    @NotNull SiteHtmlBlock.Width width) {}
