package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.location.domain.LocationIntegration;
import dev.manish.dishpatch.location.infrastructure.LocationIntegrationRepository;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Decrypts a location's integration secrets for the call about to be made (KAN-110). */
@Service
public class IntegrationCredentialsReader implements LocationIntegrations {

  private final LocationIntegrationRepository integrations;
  private final SecretCipher cipher;
  private final TenantJdbc jdbc;

  /**
   * Creates the reader.
   *
   * @param integrations reads integration settings
   * @param cipher decrypts the secrets
   * @param jdbc finds a location's tenant before any tenant is bound
   */
  public IntegrationCredentialsReader(
      LocationIntegrationRepository integrations, SecretCipher cipher, TenantJdbc jdbc) {
    this.integrations = integrations;
    this.cipher = cipher;
    this.jdbc = jdbc;
  }

  @Override
  public Optional<UUID> tenantOf(UUID locationId) {
    return jdbc.acrossTenants("select tenant_id from locations where id = :locationId")
        .param("locationId", locationId)
        .query(UUID.class)
        .optional();
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<IntegrationCredentials> credentials(
      UUID locationId, IntegrationProvider provider) {
    return integrations
        .findByLocationIdAndProvider(locationId, provider)
        .filter(LocationIntegration::isEnabled)
        .map(integration -> decrypted(integration, TenantContext.require()));
  }

  private IntegrationCredentials decrypted(LocationIntegration integration, UUID tenantId) {
    Map<String, String> secrets = new HashMap<>();
    for (String name : integration.getProvider().secretNames()) {
      integration
          .secret(name)
          .ifPresent(ciphertext ->
              secrets.put(
                  name,
                  cipher.decrypt(
                      ciphertext,
                      LocationIntegrations.secretContext(
                          tenantId,
                          integration.getLocationId(),
                          integration.getProvider(),
                          name))));
    }
    return new IntegrationCredentials(
        integration.getLocationId(), integration.getProvider(), integration.getSettings(), secrets);
  }
}
