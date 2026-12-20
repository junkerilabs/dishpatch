package dev.manish.dishpatch.shared.integration;

import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A third-party service the platform talks to, with the settings and secrets a location saves for
 * it. Adding a provider needs code for it anyway, so the list lives here and in a database CHECK
 * rather than in a table.
 */
public enum IntegrationProvider {

  /** Card payments through each location's own Stripe account (KAN-110). */
  STRIPE(
      Map.of("publishableKey", Pattern.compile("pk_(test|live)_[0-9A-Za-z]{10,247}")),
      Set.of("secretKey", "webhookSecret"));

  // Both are built with Map.of and Set.of, which cannot be changed; Error Prone cannot see that
  // through the interface types.
  @SuppressWarnings("ImmutableEnumChecker")
  private final Map<String, Pattern> settings;

  @SuppressWarnings("ImmutableEnumChecker")
  private final Set<String> secrets;

  /**
   * Describes the settings a provider takes and which of them are secret.
   *
   * @param settings each non-secret setting's name and the form its value must have
   * @param secrets the names of the settings that are stored encrypted
   */
  IntegrationProvider(Map<String, Pattern> settings, Set<String> secrets) {
    this.settings = Map.copyOf(settings);
    this.secrets = Set.copyOf(secrets);
  }

  /**
   * The names of the non-secret settings, such as a publishable key.
   *
   * @return the setting names
   */
  public Set<String> settingNames() {
    return settings.keySet();
  }

  /**
   * The names of the secrets, such as an API key, which are stored encrypted.
   *
   * @return the secret names
   */
  public Set<String> secretNames() {
    return secrets;
  }

  /**
   * Checks a non-secret setting's name and the form of its value.
   *
   * @param name the setting
   * @param value its value
   * @throws DomainException with {@link IntegrationErrorCode#INTEGRATION_SETTING_INVALID} when the
   *     provider has no such setting or the value is not in its form
   */
  public void checkSetting(String name, String value) {
    Pattern form = name == null ? null : settings.get(name);
    if (form == null) {
      throw invalid("%s has no setting %s".formatted(this, name));
    }
    if (value == null || !form.matcher(value).matches()) {
      throw invalid("%s setting %s is not in the expected form".formatted(this, name));
    }
  }

  /**
   * Checks that the provider has a secret of this name.
   *
   * @param name the secret
   * @throws DomainException with {@link IntegrationErrorCode#INTEGRATION_SETTING_INVALID} when it
   *     has none
   */
  public void checkSecretName(String name) {
    if (name == null || !secrets.contains(name)) {
      throw invalid("%s has no secret %s".formatted(this, name));
    }
  }

  /**
   * The refusal for a setting or secret the provider does not take.
   *
   * @param detail what was wrong
   * @return the exception to throw
   */
  private static DomainException invalid(String detail) {
    return new DomainException(IntegrationErrorCode.INTEGRATION_SETTING_INVALID, detail);
  }
}
