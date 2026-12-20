package dev.manish.dishpatch.shared.secrets;

import com.google.crypto.tink.Aead;
import com.google.crypto.tink.InsecureSecretKeyAccess;
import com.google.crypto.tink.KeysetHandle;
import com.google.crypto.tink.RegistryConfiguration;
import com.google.crypto.tink.TinkJsonProtoKeysetFormat;
import com.google.crypto.tink.aead.AeadConfig;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Encrypts secrets stored in the database with Google Tink's AEAD (AES-256-GCM).
 *
 * <p>Tink writes the id of the key it used at the start of every ciphertext and keeps old keys in
 * the key set for decryption, so keys rotate without any code here: add a new primary key to the
 * key set, deploy, and let the re-encryption jobs move each stored value to it (see {@link
 * #isOnPrimaryKey}). Each value is bound to where it is stored by its associated data, such as
 * {@code "tenant-mail-settings:<tenant id>:password"}, so a value copied to another row or field no
 * longer decrypts.
 *
 * <p>Ciphertexts are stored as Base64 text.
 */
@Component
@EnableConfigurationProperties(SecretsProperties.class)
public class SecretCipher {

  /** Tink's prefix byte for a ciphertext that starts with a 4-byte key id. */
  private static final byte TINK_PREFIX = 0x01;

  private static final int PREFIX_LENGTH = 5;

  private final Aead aead;
  private final int primaryKeyId;

  /**
   * Reads the key set. A missing or unreadable key set stops the application at startup.
   *
   * @param properties the key set
   * @throws IllegalStateException if the key set cannot be read or holds no AEAD key
   */
  public SecretCipher(SecretsProperties properties) {
    try {
      AeadConfig.register();
      KeysetHandle keyset =
          TinkJsonProtoKeysetFormat.parseKeyset(
              properties.keyset(), RegistryConfiguration.get(), InsecureSecretKeyAccess.get());
      this.aead = keyset.getPrimitive(RegistryConfiguration.get(), Aead.class);
      this.primaryKeyId = keyset.getPrimary().getId();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(
          "dishpatch.secrets.keyset is not a readable Tink AEAD key set", e);
    }
  }

  /**
   * Encrypts a secret with the primary key.
   *
   * @param plaintext the secret
   * @param context where the value is stored, bound to the ciphertext as associated data
   * @return the ciphertext as Base64 text
   */
  public String encrypt(String plaintext, String context) {
    try {
      byte[] ciphertext = aead.encrypt(utf8(plaintext), utf8(context));
      return Base64.getEncoder().encodeToString(ciphertext);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Could not encrypt a secret", e);
    }
  }

  /**
   * Decrypts a secret with whichever key in the key set encrypted it.
   *
   * @param ciphertext the Base64 text {@link #encrypt} returned
   * @param context the same context it was encrypted with
   * @return the secret
   * @throws IllegalStateException if the value was changed, belongs to another context or was
   *     encrypted with a key no longer in the key set
   */
  public String decrypt(String ciphertext, String context) {
    try {
      byte[] plaintext = aead.decrypt(Base64.getDecoder().decode(ciphertext), utf8(context));
      return new String(plaintext, StandardCharsets.UTF_8);
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      throw new IllegalStateException("Could not decrypt a stored secret", e);
    }
  }

  /**
   * Whether a ciphertext was made with the current primary key. A re-encryption job decrypts and
   * encrypts again every value for which this is false.
   *
   * @param ciphertext the Base64 text {@link #encrypt} returned
   * @return true if no re-encryption is needed; false for a value that is not Base64, so the job
   *     tries it and reports the failure instead of skipping it
   */
  public boolean isOnPrimaryKey(String ciphertext) {
    byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode(ciphertext);
    } catch (IllegalArgumentException notBase64) {
      return false;
    }
    return bytes.length >= PREFIX_LENGTH
        && bytes[0] == TINK_PREFIX
        && ByteBuffer.wrap(bytes, 1, 4).getInt() == primaryKeyId;
  }

  /**
   * Decrypts a value and encrypts it again with the primary key.
   *
   * @param ciphertext the stored ciphertext
   * @param context its context
   * @return the new ciphertext
   */
  public String reencrypt(String ciphertext, String context) {
    return encrypt(decrypt(ciphertext, context), context);
  }

  /**
   * Encodes text as UTF-8.
   *
   * @param text the text
   * @return its bytes
   */
  private static byte[] utf8(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
