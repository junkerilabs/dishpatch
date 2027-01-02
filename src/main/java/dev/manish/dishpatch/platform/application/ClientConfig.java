package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.domain.Branding;
import dev.manish.dishpatch.platform.domain.CustomerApp;
import java.util.Map;

/**
 * What the storefront needs to start, for one tenant (KAN-80). Holds only public values.
 *
 * @param name the business name
 * @param branding the logo, color and legal links
 * @param app the restaurant's own app in the stores
 * @param publicKeys the browser-safe keys modules add, such as {@code mapsBrowserKey}
 */
public record ClientConfig(
    String name, Branding branding, CustomerApp app, Map<String, String> publicKeys) {

  /** Copies the keys so the cached value cannot change. */
  public ClientConfig {
    publicKeys = Map.copyOf(publicKeys);
  }
}
