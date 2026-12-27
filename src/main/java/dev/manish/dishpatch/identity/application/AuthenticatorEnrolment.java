package dev.manish.dishpatch.identity.application;

/**
 * What a person adds to an authenticator app.
 *
 * @param secret the shared secret in Base32, for typing in by hand
 * @param otpauthUri the otpauth link
 * @param qrCode the link as a QR code, a PNG data URL
 */
public record AuthenticatorEnrolment(String secret, String otpauthUri, String qrCode) {

  @Override
  public String toString() {
    return "AuthenticatorEnrolment[secret=hidden]";
  }
}
