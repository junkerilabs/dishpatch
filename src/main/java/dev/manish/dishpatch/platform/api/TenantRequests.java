package dev.manish.dishpatch.platform.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** What operators send to open and rename tenants (KAN-156). */
final class TenantRequests {

  private TenantRequests() {}

  /**
   * A new tenant.
   *
   * @param slug the fixed short name: lower-case letters, digits and inner hyphens
   * @param name the name people read
   */
  record NewTenantRequest(
      @Schema(example = "pasta-palace")
          @NotBlank @Pattern(regexp = "[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")
          String slug,
      @Schema(example = "Pasta Palace") @NotBlank @Size(max = 200) String name) {}

  /**
   * A tenant's new name.
   *
   * @param name the name people read
   */
  record TenantUpdateRequest(@NotBlank @Size(max = 200) String name) {}
}
