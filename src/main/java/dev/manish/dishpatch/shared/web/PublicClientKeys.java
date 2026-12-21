package dev.manish.dishpatch.shared.web;

import java.util.Map;

/**
 * Public keys a module adds to the storefront's client configuration (KAN-80), such as a browser
 * key for maps. Each module that owns such a key declares one bean; the platform module collects
 * them, so it needs no dependency on the module. Only values safe for anyone to read belong here.
 */
@FunctionalInterface
public interface PublicClientKeys {

  /**
   * The module's public keys by name, such as {@code mapsBrowserKey}.
   *
   * @return the keys that are configured; empty when none are
   */
  Map<String, String> publicClientKeys();
}
