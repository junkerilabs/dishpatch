package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.IntegrationConnectionCheck;
import dev.manish.dishpatch.location.IntegrationConnectionCheck.ConnectionResult;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.domain.LocationIntegration;
import dev.manish.dishpatch.location.infrastructure.LocationIntegrationRepository;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.AuditEvent.Outcome;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Connects, changes, tests and disconnects a location's integrations (KAN-145), for the owner and,
 * inside the chosen tenant, for a platform operator (KAN-161). Secrets are write-only: they are
 * encrypted as they arrive and read back only masked. Every change and test is written to the
 * tenant's audit log.
 *
 * <p>No plan is checked: plans limit nothing, since plan enforcement was dropped (KAN-83).
 */
@Service
public class IntegrationSettings {

  private static final String TARGET = "location-integration";

  private final LocationRepository locations;
  private final LocationIntegrationRepository integrations;
  private final IntegrationSecrets secrets;
  private final Map<IntegrationProvider, IntegrationConnectionCheck> checks;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate reading;

  /**
   * Creates the service.
   *
   * @param locations tells whether a location exists
   * @param integrations reads and saves integrations
   * @param secrets encrypts and decrypts the secrets
   * @param checks each provider's connection check
   * @param events publishes audit entries
   * @param transactionManager reads the credentials before a connection test, whose call to the
   *     provider runs outside any transaction
   */
  IntegrationSettings(
      LocationRepository locations,
      LocationIntegrationRepository integrations,
      IntegrationSecrets secrets,
      List<IntegrationConnectionCheck> checks,
      ApplicationEventPublisher events,
      PlatformTransactionManager transactionManager) {
    this.locations = locations;
    this.integrations = integrations;
    this.secrets = secrets;
    this.checks =
        checks.stream()
            .collect(Collectors.toMap(IntegrationConnectionCheck::provider, Function.identity()));
    this.events = events;
    this.reading = new TransactionTemplate(transactionManager);
    this.reading.setReadOnly(true);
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
        .findByLocationId(locationId)
        .forEach(integration -> stored.put(integration.getProvider(), integration));
    return Arrays.stream(IntegrationProvider.values())
        .map(provider ->
            Optional.ofNullable(stored.get(provider))
                .map(this::view)
                .orElseGet(() -> View.notConnected(provider)))
        .toList();
  }

  /**
   * Connects an integration or changes it. Settings given replace every setting; each secret given
   * replaces that secret and the others are kept; {@code enabled} turns it on or off.
   *
   * @param locationId the location
   * @param provider the provider
   * @param precondition the version last read; 0 before the first connection
   * @param changes what to change
   * @return the integration after the change
   * @throws DomainException with {@code NOT_FOUND} for an unknown location, {@code
   *     PRECONDITION_FAILED} when it changed since it was read, or {@link
   *     LocationErrorCode#INTEGRATION_SETTING_INVALID} or {@link
   *     LocationErrorCode#INTEGRATION_INCOMPLETE}
   */
  @Transactional
  public View save(
      UUID locationId, IntegrationProvider provider, IfMatch precondition, Changes changes) {
    requireLocation(locationId);
    Optional<LocationIntegration> existing =
        integrations.findByLocationIdAndProvider(locationId, provider);
    precondition.check(existing.map(IntegrationSettings::shownVersion).orElse(0L));
    if (existing.isEmpty() && changes.savesNothing()) {
      throw new DomainException(
          LocationErrorCode.INTEGRATION_INCOMPLETE,
          "Save a setting or a secret to connect %s".formatted(provider));
    }
    LocationIntegration integration =
        existing.orElseGet(() -> new LocationIntegration(locationId, provider));
    if (changes.settings() != null) {
      integration.replaceSettings(changes.settings());
    }
    changes
        .secrets()
        .forEach((name, value) -> {
          if (!provider.acceptsSecret(name, value)) {
            // Never repeat the value: this text goes into the response.
            throw new DomainException(
                LocationErrorCode.INTEGRATION_SETTING_INVALID,
                "%s has no secret %s, or its value is not in the expected form"
                    .formatted(provider, name));
          }
          secrets.put(integration, name, value);
        });
    if (changes.enabled() != null) {
      integration.turnOn(changes.enabled());
    }
    LocationIntegration saved = integrations.saveAndFlush(integration);
    audit(
        existing.isPresent() ? "INTEGRATION_CHANGED" : "INTEGRATION_CONNECTED",
        Outcome.SUCCESS,
        locationId,
        provider,
        changes.names());
    return view(saved);
  }

  /**
   * Disconnects an integration, removing its settings and secrets.
   *
   * @param locationId the location
   * @param provider the provider
   * @throws DomainException with {@code NOT_FOUND} for an unknown location, or {@link
   *     LocationErrorCode#INTEGRATION_NOT_CONNECTED} when there is nothing to disconnect
   */
  @Transactional
  public void disconnect(UUID locationId, IntegrationProvider provider) {
    integrations.delete(connected(locationId, provider));
    audit("INTEGRATION_DISCONNECTED", Outcome.SUCCESS, locationId, provider, List.of());
  }

  /**
   * Checks the saved credentials with the provider, whether or not the integration is on.
   *
   * @param locationId the location
   * @param provider the provider
   * @return what the provider said
   * @throws DomainException with {@code NOT_FOUND} for an unknown location, or {@link
   *     LocationErrorCode#INTEGRATION_NOT_CONNECTED} when nothing is saved
   */
  public ConnectionResult test(UUID locationId, IntegrationProvider provider) {
    LocationIntegration integration = reading.execute(status -> connected(locationId, provider));
    ConnectionResult result = check(integration);
    audit(
        "INTEGRATION_TESTED",
        result.connected() ? Outcome.SUCCESS : Outcome.FAILURE,
        locationId,
        provider,
        List.of());
    return result;
  }

  private ConnectionResult check(LocationIntegration integration) {
    if (!integration.isComplete()) {
      return new ConnectionResult(false, "Save every setting and secret before testing.");
    }
    IntegrationCredentials credentials;
    try {
      credentials = secrets.decrypt(integration);
    } catch (IllegalStateException unreadable) {
      return new ConnectionResult(false, "A saved secret cannot be read. Save it again.");
    }
    return checks.get(integration.getProvider()).check(credentials);
  }

  /**
   * Encrypts again, with the primary key, every integration secret of the current tenant that an
   * older key encrypted. The key rotation job calls this for every tenant (KAN-143).
   *
   * @return how many integrations changed
   */
  @Transactional
  public int moveToPrimaryKey() {
    int moved = 0;
    for (LocationIntegration integration : integrations.findAll()) {
      if (secrets.moveToPrimaryKey(integration)) {
        moved++;
      }
    }
    return moved;
  }

  private LocationIntegration connected(UUID locationId, IntegrationProvider provider) {
    requireLocation(locationId);
    return integrations
        .findByLocationIdAndProvider(locationId, provider)
        .orElseThrow(() ->
            new DomainException(
                LocationErrorCode.INTEGRATION_NOT_CONNECTED,
                "This location has not connected %s".formatted(provider)));
  }

  private void requireLocation(UUID locationId) {
    if (!locations.existsById(locationId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
  }

  private View view(LocationIntegration integration) {
    return new View(
        integration.getProvider(),
        true,
        integration.isEnabled(),
        new TreeMap<>(integration.getSettings()),
        secrets.masked(integration),
        shownVersion(integration));
  }

  /** The version callers see. It starts at 1, so 0 can stand for not connected yet. */
  private static long shownVersion(LocationIntegration integration) {
    return integration.getVersion() + 1;
  }

  private void audit(
      String action,
      Outcome outcome,
      UUID locationId,
      IntegrationProvider provider,
      List<String> changed) {
    String detail =
        changed.isEmpty()
            ? provider.name()
            : "%s: %s".formatted(provider, String.join(", ", changed));
    events.publishEvent(
        new AuditEvent(action, outcome, null, TARGET, "%s:%s".formatted(locationId, provider))
            .withDetail(detail));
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

    /** Copies the maps, treating no secrets as an empty map. */
    public Changes {
      settings = settings == null ? null : Map.copyOf(settings);
      secrets = secrets == null ? Map.of() : Map.copyOf(secrets);
    }

    /** Whether there is no value to save, only at most the switch. */
    boolean savesNothing() {
      return (settings == null || settings.isEmpty()) && secrets.isEmpty();
    }

    /** What changes, by name only, for the audit log. */
    List<String> names() {
      List<String> names = new ArrayList<>();
      if (settings != null) {
        names.add("settings");
      }
      secrets.keySet().stream().sorted().forEach(names::add);
      if (enabled != null) {
        names.add(enabled ? "turned on" : "turned off");
      }
      return names;
    }

    /** Leaves the secrets out of logs. */
    @Override
    public String toString() {
      return "Changes[settings=%s, secrets=%s, enabled=%s]"
          .formatted(settings, secrets.keySet(), enabled);
    }
  }

  /**
   * An integration as people see it.
   *
   * @param provider the provider
   * @param connected whether anything is saved
   * @param enabled whether it is on
   * @param settings the settings that are not secret, by name
   * @param secrets each saved secret by name, masked
   * @param version the version for {@code If-Match}; 0 before the first connection
   */
  public record View(
      IntegrationProvider provider,
      boolean connected,
      boolean enabled,
      Map<String, String> settings,
      Map<String, String> secrets,
      long version) {

    static View notConnected(IntegrationProvider provider) {
      return new View(provider, false, false, Map.of(), Map.of(), 0);
    }
  }
}
