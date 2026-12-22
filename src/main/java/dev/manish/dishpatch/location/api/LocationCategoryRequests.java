package dev.manish.dishpatch.location.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** What operators send to keep location categories and assign them (KAN-160). */
final class LocationCategoryRequests {

  private LocationCategoryRequests() {}

  /**
   * A category's name.
   *
   * @param name the name, unique whatever its case
   */
  record CategoryRequest(@Schema(example = "Pizza") @NotBlank @Size(max = 60) String name) {}

  /**
   * A new order of the categories in use.
   *
   * @param categoryIds every category in use, each once, in the new order
   */
  record CategoryOrderRequest(@NotNull @Size(max = 200) List<@NotNull UUID> categoryIds) {}

  /**
   * The categories a location should be in.
   *
   * @param categoryIds every category, at most ten
   */
  record CategoryAssignmentRequest(@NotNull @Size(max = 10) Set<@NotNull UUID> categoryIds) {}
}
