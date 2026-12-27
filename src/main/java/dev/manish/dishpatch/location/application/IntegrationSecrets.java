package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.domain.LocationIntegration;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Component;

/**
 * Encrypts and decrypts the secrets of a location's integrations (KAN-145). Each is bound to its
 * tenant, location, provider and name, so a stored value copied to another place does not decrypt.
 */
@Component
class IntegrationSecrets {

  /** What stands for a secret's hidden characters. */
  static final String MASK = "••••";

  private static final int SHOWN_CHARACTERS = 4;

  private final SecretCipher cipher;

  IntegrationSecrets(SecretCipher cipher) {
    this.cipher = cipher;
  }

  /**
   * Encrypts a secret into an integration.
   *
   * @param integration where it is saved
   * @param name the secret's name
   * @param plain its value, already checked
   */
  void put(LocationIntegration integration, String name, String plain) {
    integration.putSecret(name, cipher.encrypt(plain, context(integration, name)));
  }

  /**
   * An integration with its secrets decrypted, for a call to the provider.
   *
   * @param integration the integration
   * @return the credentials
   * @throws IllegalStateException if a stored secret cannot be decrypted
   */
  IntegrationCredentials decrypt(LocationIntegration integration) {
    Map<String, String> secrets = new TreeMap<>();
    for (String name : integration.getProvider().secretNames()) {
      integration
          .secret(name)
          .ifPresent(
              stored -> secrets.put(name, cipher.decrypt(stored, context(integration, name))));
    }
    return new IntegrationCredentials(
        integration.getLocationId(), integration.getProvider(), integration.getSettings(), secrets);
  }

  /**
   * Each saved secret as people may see it: its last four characters. Every secret a provider takes
   * is at least 32 characters long, so those four give nothing away.
   *
   * @param integration the integration
   * @return the masked secrets by name
   */
  Map<String, String> masked(LocationIntegration integration) {
    Map<String, String> masked = new TreeMap<>();
    for (String name : integration.getProvider().secretNames()) {
      integration
          .secret(name)
          .ifPresent(stored -> masked.put(name, mask(stored, context(integration, name))));
    }
    return masked;
  }

  /**
   * Encrypts again every secret an older key encrypted.
   *
   * @param integration the integration
   * @return whether any secret was encrypted again
   */
  boolean moveToPrimaryKey(LocationIntegration integration) {
    boolean moved = false;
    for (String name : integration.getProvider().secretNames()) {
      String stored = integration.secret(name).orElse(null);
      if (stored != null && !cipher.isOnPrimaryKey(stored)) {
        integration.putSecret(name, cipher.reencrypt(stored, context(integration, name)));
        moved = true;
      }
    }
    return moved;
  }

  private String mask(String stored, String context) {
    try {
      String plain = cipher.decrypt(stored, context);
      return MASK + plain.substring(plain.length() - SHOWN_CHARACTERS);
    } catch (IllegalStateException unreadable) {
      // A secret whose key is gone still reads as saved; testing the connection says it fails.
      return MASK;
    }
  }

  private static String context(LocationIntegration integration, String name) {
    return "location-integrations:%s:%s:%s:%s"
        .formatted(
            TenantContext.require(), integration.getLocationId(), integration.getProvider(), name);
  }
}
