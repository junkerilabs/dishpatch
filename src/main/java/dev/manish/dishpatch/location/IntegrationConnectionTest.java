package dev.manish.dishpatch.location;

import dev.manish.dishpatch.shared.integration.IntegrationProvider;

/**
 * Checks a location's saved credentials with the provider itself (KAN-145). The module that talks
 * to a provider implements this for it, so the settings screen can test a connection without this
 * module knowing the provider's API.
 */
public interface IntegrationConnectionTest {

  /**
   * The provider this test checks.
   *
   * @return the provider
   */
  IntegrationProvider provider();

  /**
   * Asks the provider whether the credentials work. Never throws for a refusal or an outage; the
   * answer says what went wrong.
   *
   * @param credentials the location's settings and decrypted secrets
   * @return whether the provider accepted them, and why not
   */
  ConnectionResult test(IntegrationCredentials credentials);

  /**
   * What the provider said.
   *
   * @param connected whether it accepted the credentials
   * @param detail what to tell the owner, without any secret
   */
  record ConnectionResult(boolean connected, String detail) {}
}
