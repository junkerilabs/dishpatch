package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.StaffSignInSettings;
import dev.manish.dishpatch.identity.infrastructure.StaffSignInSettingsRepository;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Hashes staff PINs with HMAC-SHA256 and the restaurant's own random key (KAN-363).
 *
 * <p>A password hash would not protect a PIN: there are so few of them that all can be tried
 * against a stolen one. What protects them is the key, which is stored only encrypted with the
 * application's key set, outside the database. A keyed hash is also the same for the same digits,
 * so the database can keep every PIN in a restaurant different and find whose one is.
 */
final class PinHasher {

  private static final String ALGORITHM = "HmacSHA256";

  private final StaffSignInSettingsRepository settings;
  private final SecretCipher cipher;

  /**
   * Creates the hasher.
   *
   * @param settings where each restaurant's key is kept
   * @param cipher encrypts the keys
   */
  PinHasher(StaffSignInSettingsRepository settings, SecretCipher cipher) {
    this.settings = settings;
    this.cipher = cipher;
  }

  /**
   * Hashes a PIN for the current tenant, which gets its key with its first PIN. Runs in the
   * caller's transaction.
   *
   * @param pin the digits
   * @return the hash, as 64 lower-case hex digits
   */
  String hash(String pin) {
    StaffSignInSettings mine = settings.findForCurrentTenant().orElseGet(StaffSignInSettings::new);
    if (mine.getPinKeyCiphertext().isEmpty()) {
      mine.keepPinKey(cipher.encrypt(OpaqueTokens.generate(), context()));
      settings.save(mine);
    }
    return keyed(pin, mine.getPinKeyCiphertext().orElseThrow());
  }

  /**
   * Hashes a PIN someone entered, to look for whose it is.
   *
   * @param pin the digits
   * @return the hash, or empty while nobody in the restaurant has a PIN
   */
  Optional<String> hashIfUsed(String pin) {
    return settings
        .findForCurrentTenant()
        .flatMap(StaffSignInSettings::getPinKeyCiphertext)
        .map(key -> keyed(pin, key));
  }

  private String keyed(String pin, String keyCiphertext) {
    String key = cipher.decrypt(keyCiphertext, context());
    try {
      Mac mac = Mac.getInstance(ALGORITHM);
      mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.US_ASCII), ALGORITHM));
      return HexFormat.of().formatHex(mac.doFinal(pin.getBytes(StandardCharsets.US_ASCII)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("HMAC-SHA256 is required on every Java platform", e);
    }
  }

  /**
   * Encrypts the current tenant's key with the primary key, after a key rotation. Runs in the
   * caller's transaction.
   *
   * @return 1 when it moved, 0 when there was nothing to move
   */
  int moveToPrimaryKey() {
    return settings
        .findForCurrentTenant()
        .filter(mine ->
            mine.getPinKeyCiphertext().filter(key -> !cipher.isOnPrimaryKey(key)).isPresent())
        .map(mine -> {
          mine.keepPinKey(cipher.reencrypt(mine.getPinKeyCiphertext().orElseThrow(), context()));
          settings.save(mine);
          return 1;
        })
        .orElse(0);
  }

  private static String context() {
    return "staff_sign_in_settings.pin_key_ciphertext:" + TenantContext.require();
  }
}
