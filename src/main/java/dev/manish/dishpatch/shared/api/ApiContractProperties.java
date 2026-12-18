package dev.manish.dishpatch.shared.api;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the published API contract.
 *
 * @param version the contract version shown in the OpenAPI document, the build's project version
 */
@ConfigurationProperties("dishpatch.api")
public record ApiContractProperties(String version) {

  /**
   * Checks the settings.
   *
   * @throws IllegalArgumentException if the version is missing
   */
  public ApiContractProperties {
    if (version == null || version.isBlank()) {
      throw new IllegalArgumentException("dishpatch.api.version must be set");
    }
  }
}
