package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.location.domain.LocationIntegration;
import dev.manish.dishpatch.location.infrastructure.IntegrationDirectory;
import dev.manish.dishpatch.location.infrastructure.LocationIntegrationRepository;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Gives the modules that call providers a location's saved credentials. */
@Service
class ConnectedIntegrations implements LocationIntegrations {

  private final LocationIntegrationRepository integrations;
  private final IntegrationSecrets secrets;
  private final IntegrationDirectory directory;

  /**
   * Creates the service.
   *
   * @param integrations reads the saved integrations
   * @param secrets decrypts their secrets
   * @param directory finds a location's restaurant
   */
  ConnectedIntegrations(
      LocationIntegrationRepository integrations,
      IntegrationSecrets secrets,
      IntegrationDirectory directory) {
    this.integrations = integrations;
    this.secrets = secrets;
    this.directory = directory;
  }

  @Override
  @Transactional(readOnly = true)
  public boolean isOn(UUID locationId, IntegrationProvider provider) {
    return integrations
        .findByLocationIdAndProvider(locationId, provider)
        .filter(LocationIntegration::isEnabled)
        .isPresent();
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<IntegrationCredentials> credentials(
      UUID locationId, IntegrationProvider provider) {
    return integrations
        .findByLocationIdAndProvider(locationId, provider)
        .filter(LocationIntegration::isComplete)
        .map(secrets::decrypt);
  }

  @Override
  public Optional<UUID> tenantOf(UUID locationId, IntegrationProvider provider) {
    return directory.tenantOf(locationId, provider);
  }
}
