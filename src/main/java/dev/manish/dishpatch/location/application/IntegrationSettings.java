package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.IntegrationConnectionTest;
import dev.manish.dishpatch.location.IntegrationConnectionTest.ConnectionResult;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.IntegrationSettingsChanged;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.location.domain.LocationIntegration;
import dev.manish.dishpatch.location.infrastructure.LocationIntegrationRepository;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.integration.IntegrationErrorCode;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.AuditEvent.Outcome;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owners connect, change, test and disconnect a location's integrations (KAN-145). Secrets are
 * write-only: they are encrypted as they arrive, and read back only masked to their last four
 * characters. Every change and test is written to the audit log.
 */
@Service
public class IntegrationSettings {

  /** How a stored secret reads back. */
  static final String MASK = "••••";

  /** The longest secret accepted; providers' keys are far shorter. */
  static final int LONGEST_SECRET = 500;

  private static final int SHOWN_CHARACTERS = 4;
  private static final int SHORTEST_PARTLY_SHOWN = 16;
  private static final String TARGET = "location-integration";

  private final LocationRepository locations;
  private final LocationIntegrationRepository integrations;
  private final SecretCipher cipher;
  private final Map<IntegrationProvider, IntegrationConnectionTest> tests;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param locations tells whether a location exists
   * @param integrations reads and saves integrations
   * @param cipher encrypts and decrypts the secrets
   * @param tests each provider's connection test
   * @param events publishes changes and audit entries
   */
  public IntegrationSettings(
      LocationRepository locations,
      LocationIntegrationRepository integrations,
      SecretCipher cipher,
      List<IntegrationConnectionTest> tests,
      ApplicationEventPublisher events) {
    this.locations = locations;
    this.integrations = integrations;
    this.cipher = cipher;
    this.tests = new EnumMap<>(IntegrationProvider.class);
    tests.forEach(test -> this.tests.put(test.provider(), test));
    this.events = events;
  }

  /**
   * Every provider's integration at a location, connected or not.
   *
   * @param locationId the location
   * @return one view per provider, in provider order
   * @throws DomainException with {@code NOT_FOUND} for an unknown or archived location
   */
  @Transactional(readOnly = true)
  public List<View> list(UUID locationId) {
    requireLocation(locationId);
    Map<IntegrationProvider, LocationIntegration> stored = new EnumMap<>(IntegrationProvider.class);
    integrations
        .findByLocationIdOrderByProvider(locationId)
        .forEach(integration -> stored.put(integration.getProvider(), integration));
    return Arrays.stream(IntegrationProvider.values())
        .map(provider ->
            Optional.ofNullable(stored.get(provider))
                .map(this::view)
                .orElseGet(() -> View.notConnected(locationId, provider)))
        .toList();
  }

  /**
   * Connects an integration or changes it. Settings given replace every setting; each secret given
   * replaces that secret and the others are kept; {@code enabled} turns it on or off.
   *
   * @param locationId the location
   * @param provider the provider
   * @param ifMatch the version the owner last read; 0 before the first connection
   * @param changes what to change
   * @return the integration after the change
   * @throws DomainException with {@code NOT_FOUND} for an unknown location, {@code
   *     PRECONDITION_FAILED} when it changed since it was read, or an {@link IntegrationErrorCode}
   *     for a setting, secret or turn-on the provider refuses
   */
  @Transactional
  public View save(
      UUID locationId, IntegrationProvider provider, IfMatch ifMatch, Changes changes) {
    requireLocation(locationId);
    Optional<LocationIntegration> existing =
        integrations.findByLocationIdAndProvider(locationId, provider);
    ifMatch.check(existing.map(integration -> integration.getVersion() + 1).orElse(0L));
    LocationIntegration integration =
        existing.orElseGet(() -> new LocationIntegration(locationId, provider));
    if (changes.settings() != null) {
      integration.replaceSettings(changes.settings());
    }
    UUID tenantId = TenantContext.require();
    changes
        .secrets()
        .forEach((name, value) -> {
          provider.checkSecretName(name);
          if (value == null || value.isBlank() || value.length() > LONGEST_SECRET) {
            throw new DomainException(
                IntegrationErrorCode.INTEGRATION_SETTING_INVALID,
                "Secret " + name + " must be 1 to " + LONGEST_SECRET + " characters");
          }
          integration.putSecret(
              name,
              cipher.encrypt(
                  value, LocationIntegrations.secretContext(tenantId, locationId, provider, name)));
        });
    if (Boolean.TRUE.equals(changes.enabled())) {
      integration.enable();
    } else if (Boolean.FALSE.equals(changes.enabled())) {
      integration.disable();
    }
    LocationIntegration saved = integrations.saveAndFlush(integration);
    events.publishEvent(new IntegrationSettingsChanged(locationId, provider));
    audit(
        existing.isPresent() ? "INTEGRATION_CHANGED" : "INTEGRATION_CONNECTED",
        Outcome.SUCCESS,
        locationId,
        provider);
    return view(saved);
  }

  /**
   * Disconnects an integration, removing its settings and secrets.
   *
   * @param locationId the location
   * @param provider the provider
   * @throws DomainException with {@code NOT_FOUND} for an unknown location, or {@link
   *     IntegrationErrorCode#INTEGRATION_NOT_CONNECTED} when there is nothing to disconnect
   */
  @Transactional
  public void disconnect(UUID locationId, IntegrationProvider provider) {
    requireLocation(locationId);
    integrations.delete(connected(locationId, provider));
    events.publishEvent(new IntegrationSettingsChanged(locationId, provider));
    audit("INTEGRATION_DISCONNECTED", Outcome.SUCCESS, locationId, provider);
  }

  /**
   * Checks the saved credentials with the provider, whether or not the integration is on.
   *
   * @param locationId the location
   * @param provider the provider
   * @return what the provider said
   * @throws DomainException with {@code NOT_FOUND} for an unknown location, or {@link
   *     IntegrationErrorCode#INTEGRATION_NOT_CONNECTED} when nothing is saved
   */
  @Transactional
  public ConnectionResult test(UUID locationId, IntegrationProvider provider) {
    requireLocation(locationId);
    LocationIntegration integration = connected(locationId, provider);
    IntegrationConnectionTest test = tests.get(provider);
    ConnectionResult result;
    if (!integration.getSettings().keySet().containsAll(provider.settingNames())
        || provider.secretNames().stream().anyMatch(name -> integration.secret(name).isEmpty())) {
      result = new ConnectionResult(false, "Save every setting and secret before testing.");
    } else if (test == null) {
      result = new ConnectionResult(false, provider + " connections cannot be tested yet.");
    } else {
      result = testWith(test, integration);
    }
    audit(
        "INTEGRATION_TESTED",
        result.connected() ? Outcome.SUCCESS : Outcome.FAILURE,
        locationId,
        provider);
    return result;
  }

  private ConnectionResult testWith(
      IntegrationConnectionTest test, LocationIntegration integration) {
    IntegrationCredentials credentials;
    try {
      credentials = credentials(integration);
    } catch (IllegalStateException unreadable) {
      return new ConnectionResult(false, "A saved secret cannot be read. Save it again.");
    }
    return test.test(credentials);
  }

  private LocationIntegration connected(UUID locationId, IntegrationProvider provider) {
    return integrations
        .findByLocationIdAndProvider(locationId, provider)
        .orElseThrow(() ->
            new DomainException(
                IntegrationErrorCode.INTEGRATION_NOT_CONNECTED,
                "This location has not connected " + provider));
  }

  private void requireLocation(UUID locationId) {
    if (locations.findById(locationId).isEmpty()) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
  }

  private IntegrationCredentials credentials(LocationIntegration integration) {
    Map<String, String> secrets = new TreeMap<>();
    integration
        .getProvider()
        .secretNames()
        .forEach(name -> secrets.put(name, decrypt(integration, name).orElseThrow()));
    return new IntegrationCredentials(
        integration.getLocationId(), integration.getProvider(), integration.getSettings(), secrets);
  }

  private Optional<String> decrypt(LocationIntegration integration, String name) {
    return integration
        .secret(name)
        .map(ciphertext ->
            cipher.decrypt(
                ciphertext,
                LocationIntegrations.secretContext(
                    TenantContext.require(),
                    integration.getLocationId(),
                    integration.getProvider(),
                    name)));
  }

  private View view(LocationIntegration integration) {
    Map<String, String> masked = new TreeMap<>();
    for (String name : integration.getProvider().secretNames()) {
      if (integration.secret(name).isPresent()) {
        masked.put(name, mask(integration, name));
      }
    }
    return new View(
        integration.getLocationId(),
        integration.getProvider(),
        true,
        integration.isEnabled(),
        new TreeMap<>(integration.getSettings()),
        masked,
        integration.getVersion() + 1);
  }

  /** A secret as it reads back: its last four characters only when it is long enough to spare. */
  private String mask(LocationIntegration integration, String name) {
    try {
      String plain = decrypt(integration, name).orElseThrow();
      return plain.length() >= SHORTEST_PARTLY_SHOWN
          ? MASK + plain.substring(plain.length() - SHOWN_CHARACTERS)
          : MASK;
    } catch (IllegalStateException unreadable) {
      // A secret saved under a key that is gone still reads as saved; a test will say it fails.
      return MASK;
    }
  }

  private void audit(
      String action, Outcome outcome, UUID locationId, IntegrationProvider provider) {
    events.publishEvent(new AuditEvent(action, outcome, null, TARGET, locationId + ":" + provider));
  }

  /**
   * What to change.
   *
   * @param settings the new settings, replacing them all, or {@code null} to keep them
   * @param secrets the secrets to replace by name; others are kept
   * @param enabled true to turn it on, false to turn it off, or {@code null} to leave it
   */
  public record Changes(
      Map<String, String> settings, Map<String, String> secrets, Boolean enabled) {

    /** Copies the secrets, treating none as an empty map. */
    public Changes {
      secrets = secrets == null ? Map.of() : Map.copyOf(secrets);
    }
  }

  /**
   * An integration as the owner sees it.
   *
   * @param locationId the location
   * @param provider the provider
   * @param connected whether anything is saved
   * @param enabled whether it is on
   * @param settings the non-secret settings by name
   * @param secrets each saved secret by name, masked
   * @param version the version for {@code If-Match}; 0 before the first connection
   */
  public record View(
      UUID locationId,
      IntegrationProvider provider,
      boolean connected,
      boolean enabled,
      Map<String, String> settings,
      Map<String, String> secrets,
      long version) {

    static View notConnected(UUID locationId, IntegrationProvider provider) {
      return new View(locationId, provider, false, false, Map.of(), Map.of(), 0);
    }
  }
}
