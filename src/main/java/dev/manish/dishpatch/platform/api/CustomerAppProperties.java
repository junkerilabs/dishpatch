package dev.manish.dishpatch.platform.api;

import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * What holds for every restaurant's own app, since all are made from one code base (KAN-430).
 *
 * @param oldestVersion the oldest version that still works with this backend, such as {@code
 *     1.4.0}; an older app asks the diner to update. Empty means that every version works
 */
@Validated
@ConfigurationProperties("dishpatch.customer-app")
public record CustomerAppProperties(
    @Pattern(regexp = "(\\d{1,4}\\.\\d{1,4}\\.\\d{1,4})?") String oldestVersion) {

  /** The version, or {@code null} when every version works. */
  String oldest() {
    return oldestVersion == null || oldestVersion.isEmpty() ? null : oldestVersion;
  }
}
