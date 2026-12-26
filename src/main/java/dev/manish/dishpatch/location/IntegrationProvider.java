package dev.manish.dishpatch.location;

import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A third-party service a location connects with its own account (KAN-145), with the settings and
 * secrets it saves for it. Adding one needs code for it anyway, so the list lives here and in a
 * database CHECK rather than in a table. Stripe is not one of them: locations connect to it through
 * the platform's account, with no keys of their own (ADR 0019).
 */
public enum IntegrationProvider {

  /**
   * Deliveries by DoorDash Drive. The three access values come from an access key in DoorDash's
   * Developer Portal. The fourth is one the restaurant makes up and also enters there: DoorDash
   * does not sign its webhooks, it sends this value in each one's {@code Authorization} header. A
   * {@code Bearer} value is refused, because this API reads those as its own access tokens.
   */
  DOORDASH(
      Map.of(
          Fields.DEVELOPER_ID, Pattern.compile("[A-Za-z0-9-]{8,64}"),
          Fields.KEY_ID, Pattern.compile("[A-Za-z0-9-]{8,64}")),
      Map.of(
          // Whole base64url groups of at least 32 bytes, which the HS256 signature needs.
          Fields.SIGNING_SECRET_FIELD,
              Pattern.compile(
                  "(?=[\\w-]{43})(?:[\\w-]{4}){10,50}(?:[\\w-]{2}(?:==)?|[\\w-]{3}=?)?"),
          Fields.WEBHOOK_AUTHORIZATION_FIELD,
              Pattern.compile("(?!(?i:bearer))[\\x21-\\x7E][\\x20-\\x7E]{30,198}[\\x21-\\x7E]")));

  // Both are built with Map.copyOf, which cannot be changed; Error Prone cannot see that through
  // the interface types.
  @SuppressWarnings("ImmutableEnumChecker")
  private final Map<String, Pattern> settings;

  @SuppressWarnings("ImmutableEnumChecker")
  private final Map<String, Pattern> secrets;

  IntegrationProvider(Map<String, Pattern> settings, Map<String, Pattern> secrets) {
    this.settings = Map.copyOf(settings);
    this.secrets = Map.copyOf(secrets);
  }

  /**
   * The names of the settings that are not secret, such as an account id.
   *
   * @return the setting names
   */
  public Set<String> settingNames() {
    return settings.keySet();
  }

  /**
   * The names of the secrets, such as a signing key, which are stored encrypted.
   *
   * @return the secret names
   */
  public Set<String> secretNames() {
    return secrets.keySet();
  }

  /**
   * Whether the provider has a setting of this name and the value is in its form.
   *
   * @param name the setting
   * @param value its value
   * @return true when both hold
   */
  public boolean acceptsSetting(String name, String value) {
    return accepts(settings, name, value);
  }

  /**
   * Whether the provider has a secret of this name and the value is in its form.
   *
   * @param name the secret
   * @param value its plain value
   * @return true when both hold
   */
  public boolean acceptsSecret(String name, String value) {
    return accepts(secrets, name, value);
  }

  private static boolean accepts(Map<String, Pattern> forms, String name, String value) {
    Pattern form = name == null ? null : forms.get(name);
    return form != null && value != null && form.matcher(value).matches();
  }

  /** The names each value is saved and sent under. */
  public static final class Fields {

    /** DoorDash's id for the restaurant's developer account. */
    public static final String DEVELOPER_ID = "developerId";

    /** DoorDash's id for the access key. */
    public static final String KEY_ID = "keyId";

    /** The access key's secret, which signs each request to DoorDash. */
    public static final String SIGNING_SECRET_FIELD = "signingSecret";

    /** What DoorDash sends in the {@code Authorization} header of its webhooks. */
    public static final String WEBHOOK_AUTHORIZATION_FIELD = "webhookAuthorization";

    private Fields() {}
  }
}
