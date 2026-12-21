package dev.manish.dishpatch.payment.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.stripe.StripeClient;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.IntegrationSettingsChanged;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class StripeClientsTest {

  private static final StripeProperties PROPERTIES =
      new StripeProperties(
          Duration.ofSeconds(5), Duration.ofSeconds(30), 2, Duration.ofMinutes(5), null);

  private final UUID location = UUID.randomUUID();
  private final LocationIntegrations integrations = mock(LocationIntegrations.class);
  private final StripeClients clients = new StripeClients(integrations, PROPERTIES);
  private TenantContext.Scope tenant;

  @BeforeEach
  void bindTenant() {
    tenant = TenantContext.open(UUID.randomUUID());
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void forLocation_buildsOneClientAndKeepsIt() {
    configured();

    StripeClient first = clients.forLocation(location);

    assertThat(clients.forLocation(location)).isSameAs(first);
    verify(integrations, times(1)).credentials(location, IntegrationProvider.STRIPE);
  }

  @Test
  void settingsChange_dropsTheClient_onlyForStripe() {
    configured();
    StripeClient first = clients.forLocation(location);

    clients.onSettingsChanged(new IntegrationSettingsChanged(location, null));
    assertThat(clients.forLocation(location)).isSameAs(first);

    clients.onSettingsChanged(new IntegrationSettingsChanged(location, IntegrationProvider.STRIPE));
    assertThat(clients.forLocation(location)).isNotSameAs(first);
  }

  @Test
  void forLocation_keepsTenantsApart() {
    configured();
    StripeClient mine = clients.forLocation(location);

    try (TenantContext.Scope other = TenantContext.open(UUID.randomUUID())) {
      assertThat(clients.forLocation(location)).isNotSameAs(mine);
    }
  }

  @Test
  void forLocation_refusesLocationsWithoutStripe() {
    when(integrations.credentials(location, IntegrationProvider.STRIPE))
        .thenReturn(Optional.empty());

    assertNotConfigured();
  }

  @Test
  void forLocation_refusesKeysThatCannotBeDecrypted() {
    when(integrations.credentials(location, IntegrationProvider.STRIPE))
        .thenThrow(new IllegalStateException("Could not decrypt a stored secret"));

    assertNotConfigured();
  }

  private void configured() {
    when(integrations.credentials(location, IntegrationProvider.STRIPE))
        .thenReturn(
            Optional.of(
                new IntegrationCredentials(
                    location,
                    IntegrationProvider.STRIPE,
                    Map.of(),
                    Map.of(StripeClients.SECRET_KEY_FIELD, TestData.secret("sk_test_", 24)))));
  }

  private void assertNotConfigured() {
    assertThatThrownBy(() -> clients.forLocation(location))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(PaymentErrorCode.PAYMENTS_NOT_CONFIGURED));
  }
}
