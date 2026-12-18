package dev.manish.architecturefixtures.valid.menu.api;

import dev.manish.dishpatch.shared.validation.Slug;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RenameMenuItemRequest(
    @NotBlank @Size(max = 80) String name, @Slug String slug, int position) {

  static final String DEFAULT_NAME = "Untitled";
}
