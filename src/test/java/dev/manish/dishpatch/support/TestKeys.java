package dev.manish.dishpatch.support;

import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/** Throwaway private keys, made for each run so none is ever committed. */
public final class TestKeys {

  private TestKeys() {}

  /**
   * A new RSA private key in the form the access-token settings take.
   *
   * @param bits the key size
   * @return Base64 of the key's PKCS#8 DER form
   */
  public static String rsa(int bits) {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(bits);
      return Base64.getEncoder()
          .encodeToString(generator.generateKeyPair().getPrivate().getEncoded());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("Every JDK has RSA", e);
    }
  }
}
