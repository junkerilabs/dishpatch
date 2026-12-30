package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.domain.DeviceAllowance;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * How many tills and kitchen screens a location may have, and has.
 *
 * @param limit how many it may have paired at once
 * @param paired how many it has
 */
public record DeviceLimitResponse(
    @Schema(example = "3") int limit,
    @Schema(description = "More than the limit when that was lowered", example = "2") int paired) {

  static DeviceLimitResponse from(DeviceAllowance allowance) {
    return new DeviceLimitResponse(allowance.limit(), allowance.paired());
  }
}
