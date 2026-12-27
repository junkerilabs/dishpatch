package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.shared.secrets.SecretCipher;
import java.time.Clock;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * Authenticator app secrets as they are stored: encrypted, and bound to their owner so one person's
 * secret cannot be copied to another. Shared by operators (KAN-199) and restaurant staff (KAN-182).
 */
final class AuthenticatorSecrets {

  private final SecretCipher cipher;
  private final Clock clock;
  private final TotpCodes totp;
  private final String column;

  /**
   * Creates the secrets of one table.
   *
   * @param cipher encrypts the secrets
   * @param clock the time a code is checked against
   * @param issuer the name an authenticator app shows above the code
   * @param column the table and column that store the ciphertext, which it is bound to
   */
  AuthenticatorSecrets(SecretCipher cipher, Clock clock, String issuer, String column) {
    this.cipher = cipher;
    this.clock = clock;
    this.totp = new TotpCodes(issuer);
    this.column = column;
  }

  /**
   * A new random secret.
   *
   * @param ownerId whose it is
   * @param account the account name the app shows, the owner's email
   * @return what is stored and what the owner adds to their app
   */
  NewSecret create(UUID ownerId, String account) {
    byte[] secret = totp.newSecret();
    String text = totp.encode(secret);
    String uri = totp.otpauthUri(account, secret);
    return new NewSecret(
        cipher.encrypt(text, context(ownerId)),
        new AuthenticatorEnrolment(text, uri, TotpCodes.qrCode(uri)));
  }

  /**
   * The step a typed code belongs to, if it is right now.
   *
   * @param ownerId whose secret it is
   * @param ciphertext the stored secret
   * @param code six digits
   * @return the 30-second step, or empty for a wrong code
   */
  OptionalLong matchingStep(UUID ownerId, String ciphertext, String code) {
    byte[] secret = totp.decode(cipher.decrypt(ciphertext, context(ownerId)));
    return totp.matchingStep(secret, code, clock.instant());
  }

  /**
   * The same secret encrypted with the primary key, after a key rotation.
   *
   * @param ownerId whose secret it is
   * @param ciphertext the stored secret
   * @return the new ciphertext, or empty when it is on the primary key already
   */
  Optional<String> moveToPrimaryKey(UUID ownerId, String ciphertext) {
    return cipher.isOnPrimaryKey(ciphertext)
        ? Optional.empty()
        : Optional.of(cipher.reencrypt(ciphertext, context(ownerId)));
  }

  private String context(UUID ownerId) {
    return "%s:%s".formatted(column, ownerId);
  }

  /**
   * A new secret.
   *
   * @param ciphertext what is stored
   * @param enrolment what the owner adds to their app
   */
  record NewSecret(String ciphertext, AuthenticatorEnrolment enrolment) {

    @Override
    public String toString() {
      return "NewSecret[hidden]";
    }
  }
}
