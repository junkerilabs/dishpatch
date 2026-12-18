package dev.manish.architecturefixtures.unboundedstring.menu.api;

import jakarta.validation.constraints.NotBlank;

public record RenameMenuRequest(@NotBlank String name) {}
