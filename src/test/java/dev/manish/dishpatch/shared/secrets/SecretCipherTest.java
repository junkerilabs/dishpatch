package dev.manish.dishpatch.shared.secrets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.ThrowawayKeysets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class SecretCipherTest {

  private static final String SECRET = TestData.secret("", 16);
  private static final String CONTEXT = "tenant-mail-settings:t1:password";

  private final String keyset = ThrowawayKeysets.generate();
  private final SecretCipher cipher = ThrowawayKeysets.cipher(keyset);

  @Test
  void encrypt_thenDecrypt_givesTheSecretBack() {
    String ciphertext = cipher.encrypt(SECRET + " pässword", CONTEXT);

    assertThat(ciphertext).doesNotContain(SECRET);
    assertThat(cipher.decrypt(ciphertext, CONTEXT)).isEqualTo(SECRET + " pässword");
    assertThat(cipher.isOnPrimaryKey(ciphertext)).isTrue();
  }

  @Test
  void encrypt_sameSecretTwice_givesDifferentCiphertexts() {
    assertThat(cipher.encrypt(SECRET, CONTEXT)).isNotEqualTo(cipher.encrypt(SECRET, CONTEXT));
  }

  @Test
  void decrypt_tamperedValue_isRefused() {
    byte[] bytes = Base64.getDecoder().decode(cipher.encrypt(SECRET, CONTEXT));
    bytes[bytes.length - 1] ^= 1;
    String tampered = Base64.getEncoder().encodeToString(bytes);

    assertThatIllegalStateException()
        .isThrownBy(() -> cipher.decrypt(tampered, CONTEXT))
        .withMessageNotContaining(SECRET);
  }

  @Test
  void decrypt_otherContext_isRefused() {
    String ciphertext = cipher.encrypt(SECRET, CONTEXT);

    assertThatIllegalStateException()
        .isThrownBy(() -> cipher.decrypt(ciphertext, "tenant-mail-settings:t2:password"));
  }

  @Test
  void decrypt_notBase64_isRefused() {
    assertThatIllegalStateException().isThrownBy(() -> cipher.decrypt("not base64!", CONTEXT));
  }

  @Test
  void decrypt_keyRemovedFromKeyset_isRefused() {
    String ciphertext = cipher.encrypt(SECRET, CONTEXT);
    SecretCipher otherKeys = ThrowawayKeysets.cipher(ThrowawayKeysets.generate());

    assertThatIllegalStateException().isThrownBy(() -> otherKeys.decrypt(ciphertext, CONTEXT));
  }

  @Test
  void rotation_oldValuesStillDecryptAndMoveToTheNewPrimaryKey() {
    String oldCiphertext = cipher.encrypt(SECRET, CONTEXT);
    SecretCipher rotated = ThrowawayKeysets.cipher(ThrowawayKeysets.rotate(keyset));

    assertThat(rotated.isOnPrimaryKey(oldCiphertext)).isFalse();
    assertThat(rotated.decrypt(oldCiphertext, CONTEXT)).isEqualTo(SECRET);

    String moved = rotated.reencrypt(oldCiphertext, CONTEXT);

    assertThat(rotated.isOnPrimaryKey(moved)).isTrue();
    assertThat(rotated.decrypt(moved, CONTEXT)).isEqualTo(SECRET);
    assertThat(cipher.isOnPrimaryKey(moved)).isFalse();
  }

  @Test
  void isOnPrimaryKey_valueWithoutTinkPrefix_isFalse() {
    assertThat(cipher.isOnPrimaryKey(Base64.getEncoder().encodeToString(new byte[] {1, 2})))
        .isFalse();
    assertThat(cipher.isOnPrimaryKey(Base64.getEncoder().encodeToString(new byte[8]))).isFalse();
  }

  @Test
  void isOnPrimaryKey_valueThatIsNotBase64_isFalse() {
    assertThat(cipher.isOnPrimaryKey("not base64!")).isFalse();
  }

  @Test
  void constructor_unreadableKeyset_stopsStartup() {
    SecretsProperties placeholder = new SecretsProperties("replace-with-tink-keyset-json");

    assertThatIllegalStateException()
        .isThrownBy(() -> new SecretCipher(placeholder))
        .withMessageContaining("dishpatch.secrets.keyset");
  }

  @Test
  void properties_toString_leavesTheKeysetOut() {
    assertThat(new SecretsProperties(keyset).toString()).doesNotContain(keyset).contains("hidden");
  }
}
