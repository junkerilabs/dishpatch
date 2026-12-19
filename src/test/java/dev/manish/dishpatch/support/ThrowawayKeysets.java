package dev.manish.dishpatch.support;

import com.google.crypto.tink.InsecureSecretKeyAccess;
import com.google.crypto.tink.KeysetHandle;
import com.google.crypto.tink.RegistryConfiguration;
import com.google.crypto.tink.TinkJsonProtoKeysetFormat;
import com.google.crypto.tink.aead.AeadConfig;
import com.google.crypto.tink.aead.PredefinedAeadParameters;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.secrets.SecretsProperties;
import java.security.GeneralSecurityException;

/** Throwaway Tink key sets for tests, made fresh each time so no key is committed. */
public final class ThrowawayKeysets {

  private ThrowawayKeysets() {}

  /**
   * A new key set with one AES-256-GCM key.
   *
   * @return the key set in Tink's JSON format
   */
  public static String generate() {
    try {
      AeadConfig.register();
      KeysetHandle keyset =
          KeysetHandle.generateNew(
              PredefinedAeadParameters.AES256_GCM, RegistryConfiguration.get());
      return serialize(keyset);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * The key set with a new primary key added, as a key rotation leaves it; the old keys stay for
   * decryption.
   *
   * @param keyset the key set in Tink's JSON format
   * @return the rotated key set in Tink's JSON format
   */
  public static String rotate(String keyset) {
    try {
      KeysetHandle current =
          TinkJsonProtoKeysetFormat.parseKeyset(
              keyset, RegistryConfiguration.get(), InsecureSecretKeyAccess.get());
      KeysetHandle rotated =
          KeysetHandle.newBuilder(current)
              .addEntry(
                  KeysetHandle.generateEntryFromParameters(PredefinedAeadParameters.AES256_GCM)
                      .withRandomId()
                      .makePrimary())
              .build();
      return serialize(rotated);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * A cipher over a key set.
   *
   * @param keyset the key set in Tink's JSON format
   * @return the cipher
   */
  public static SecretCipher cipher(String keyset) {
    return new SecretCipher(new SecretsProperties(keyset));
  }

  private static String serialize(KeysetHandle keyset) throws GeneralSecurityException {
    return TinkJsonProtoKeysetFormat.serializeKeyset(
        keyset, RegistryConfiguration.get(), InsecureSecretKeyAccess.get());
  }
}
