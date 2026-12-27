package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.printing.domain.LocationBroker;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Encrypts and decrypts the passwords of locations' own brokers (KAN-210). Each is bound to its
 * tenant and location, so a stored value copied to another place does not decrypt.
 */
@Component
class BrokerPasswords {

  private final SecretCipher cipher;

  BrokerPasswords(SecretCipher cipher) {
    this.cipher = cipher;
  }

  String encrypt(String password, UUID locationId) {
    return cipher.encrypt(password, context(locationId));
  }

  String decrypt(String encrypted, UUID locationId) {
    return cipher.decrypt(encrypted, context(locationId));
  }

  /** Encrypts a broker's password again if an older key encrypted it, and says whether it did. */
  boolean moveToPrimaryKey(LocationBroker broker) {
    String stored = broker.getPasswordEncrypted();
    if (cipher.isOnPrimaryKey(stored)) {
      return false;
    }
    broker.change(broker.server(), cipher.reencrypt(stored, context(broker.getLocationId())));
    return true;
  }

  private static String context(UUID locationId) {
    return "location-brokers:%s:%s:password".formatted(TenantContext.require(), locationId);
  }
}
