package dev.manish.dishpatch.support;

import com.webauthn4j.converter.util.ObjectConverter;
import com.webauthn4j.data.PublicKeyCredentialCreationOptions;
import com.webauthn4j.data.PublicKeyCredentialRequestOptions;
import com.webauthn4j.data.client.Origin;
import com.webauthn4j.test.authenticator.webauthn.NoneAttestationAuthenticator;
import com.webauthn4j.test.authenticator.webauthn.WebAuthnAuthenticatorAdaptor;
import com.webauthn4j.test.client.ClientPlatform;
import java.util.Base64;
import java.util.Map;

/**
 * A browser on one website together with the device that holds its passkeys (KAN-190), played by
 * WebAuthn4J's emulator. It takes the options the API answers and gives back what a browser's
 * {@code PublicKeyCredential.toJSON()} would.
 */
public final class PasskeyDevice {

  private final ObjectConverter converter = new ObjectConverter();
  private final ClientPlatform browser;

  /**
   * A new device without passkeys.
   *
   * @param origin the website the browser is on
   */
  public PasskeyDevice(String origin) {
    this.browser =
        new ClientPlatform(
            new Origin(origin),
            new WebAuthnAuthenticatorAdaptor(new NoneAttestationAuthenticator()));
  }

  /**
   * Opens another website in the browser, with the same device.
   *
   * @param origin the website
   */
  public void visit(String origin) {
    browser.setOrigin(new Origin(origin));
  }

  /**
   * Creates a passkey, as {@code navigator.credentials.create} does.
   *
   * @param publicKey the options, as JSON
   * @return the new credential
   */
  public Map<String, Object> create(String publicKey) {
    var credential =
        browser.create(
            converter
                .getJsonConverter()
                .readValue(publicKey, PublicKeyCredentialCreationOptions.class));
    var response = credential.getResponse();
    return answer(
        credential.getRawId(),
        Map.of(
            "attestationObject", encode(response.getAttestationObject()),
            "clientDataJSON", encode(response.getClientDataJSON()),
            "transports", new String[] {"internal", "hybrid"}));
  }

  /**
   * Uses a passkey, as {@code navigator.credentials.get} does.
   *
   * @param publicKey the options, as JSON
   * @return the signed answer
   */
  public Map<String, Object> get(String publicKey) {
    var credential =
        browser.get(
            converter
                .getJsonConverter()
                .readValue(publicKey, PublicKeyCredentialRequestOptions.class));
    var response = credential.getResponse();
    return answer(
        credential.getRawId(),
        Map.of(
            "authenticatorData", encode(response.getAuthenticatorData()),
            "clientDataJSON", encode(response.getClientDataJSON()),
            "signature", encode(response.getSignature()),
            "userHandle", encode(response.getUserHandle())));
  }

  /**
   * Uses a passkey the way a phone does for an app, which signs with the app's name rather than a
   * website's address.
   *
   * @param publicKey the options, as JSON
   * @param app how the phone names the app
   * @return the signed answer
   */
  public Map<String, Object> get(String publicKey, String app) {
    Origin website = browser.getOrigin();
    browser.setOrigin(new Origin(app));
    try {
      return get(publicKey);
    } finally {
      browser.setOrigin(website);
    }
  }

  private static Map<String, Object> answer(byte[] id, Map<String, Object> response) {
    return Map.of(
        "id",
        encode(id),
        "rawId",
        encode(id),
        "type",
        "public-key",
        "authenticatorAttachment",
        "platform",
        "clientExtensionResults",
        Map.of(),
        "response",
        response);
  }

  private static String encode(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
}
