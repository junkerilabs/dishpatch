package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.DeviceLimits;
import dev.manish.dishpatch.shared.tenancy.TenantDirectory;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Operators decide how many tills and kitchen screens a location may have paired at once (KAN-362).
 * The restaurant's own staff only read it.
 */
@RestController
@RequestMapping(PlatformDeviceLimitController.PATH)
@PreAuthorize("hasRole('OPERATOR')")
public class PlatformDeviceLimitController {

  static final String PATH =
      "/api/v1/platform/tenants/{tenantId}/locations/{locationId}/device-limit";

  private final DeviceLimits limits;
  private final TenantDirectory tenants;

  PlatformDeviceLimitController(DeviceLimits limits, TenantDirectory tenants) {
    this.limits = limits;
    this.tenants = tenants;
  }

  /**
   * A location's limit.
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   * @return the limit and how many devices are paired
   */
  @GetMapping
  @Operation(
      operationId = "getTenantDeviceLimit",
      summary = "Read how many tills and kitchen screens a location may have")
  public DeviceLimitResponse getTenantDeviceLimit(
      @PathVariable UUID tenantId, @PathVariable UUID locationId) {
    return DeviceLimitResponse.from(tenants.within(tenantId, () -> limits.at(locationId)));
  }

  /**
   * Changes a location's limit. The restaurant's audit log names the operator.
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   * @param request the new limit
   * @return the limit and how many devices are paired
   */
  @PutMapping
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(
      operationId = "changeTenantDeviceLimit",
      summary = "Change how many tills and kitchen screens a location may have",
      description = "A lower limit unpairs nothing; it only stops new devices.")
  public DeviceLimitResponse changeTenantDeviceLimit(
      @PathVariable UUID tenantId,
      @PathVariable UUID locationId,
      @Valid @RequestBody DeviceLimitRequest request) {
    return DeviceLimitResponse.from(
        tenants.within(tenantId, () -> limits.change(locationId, request.limit())));
  }

  /**
   * A new limit.
   *
   * @param limit how many devices the location may have paired at once
   */
  public record DeviceLimitRequest(@NotNull @Min(0) @Max(DeviceLimits.HIGHEST) Integer limit) {}
}
