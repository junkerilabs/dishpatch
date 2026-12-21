package dev.manish.dishpatch.payment.infrastructure;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.stripe.StripeClient;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.IntegrationSettingsChanged;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * One Stripe client per location, built from that location's own decrypted secret key (KAN-110).
 * There is no platform-wide key. A {@link StripeClient} is thread-safe, so each is cached briefly
 * with Caffeine and dropped when the location's settings change.
 */
@Component
@EnableConfigurationProperties({StripeProperties.class, StripePlatformProperties.class})
public class StripeClients {

  /** The Stripe secret's name in the location's integration settings. */
  static final String SECRET_KEY_FIELD = "secretKey";

  /** The setting that holds the key a browser uses with Stripe.js. */
  static final String PUBLISHABLE_KEY_FIELD = "publishableKey";

  private static final Logger LOG = LoggerFactory.getLogger(StripeClients.class);
  private static final int MAX_CLIENTS = 10_000;

  private final LocationIntegrations integrations;
  private final StripeProperties properties;
  private final Cache<Key, StripeAccount> clients;

  /**
   * Creates the cache.
   *
   * @param integrations reads each location's Stripe settings
   * @param properties timeouts, retries and how long a client is kept
   */
  public StripeClients(LocationIntegrations integrations, StripeProperties properties) {
    this.integrations = integrations;
    this.properties = properties;
    this.clients =
        Caffeine.newBuilder()
            .expireAfterWrite(properties.clientTtl())
            .maximumSize(MAX_CLIENTS)
            .build();
  }

  /**
   * The Stripe client of a location in the current tenant.
   *
   * @param locationId the location
   * @return its client
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} when the location
   *     has not turned on Stripe or its saved key cannot be read
   */
  public StripeClient forLocation(UUID locationId) {
    return account(locationId).client();
  }

  /**
   * The Stripe account of a location in the current tenant: its client and the key its checkout
   * page uses with Stripe.js.
   *
   * @param locationId the location
   * @return its account
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} when the location
   *     has not turned on Stripe or its saved key cannot be read
   */
  public StripeAccount account(UUID locationId) {
    return clients.get(new Key(TenantContext.require(), locationId), key -> build(locationId));
  }

  /**
   * Drops a location's cached client once its Stripe settings change and the change is committed.
   *
   * @param event the change
   */
  @TransactionalEventListener(fallbackExecution = true)
  public void onSettingsChanged(IntegrationSettingsChanged event) {
    if (event.provider() == IntegrationProvider.STRIPE) {
      evict(event.locationId());
    }
  }

  /**
   * Drops a location's cached client, so the next call reads its keys again.
   *
   * @param locationId the location
   */
  public void evict(UUID locationId) {
    clients.invalidate(new Key(TenantContext.require(), locationId));
  }

  private StripeAccount build(UUID locationId) {
    IntegrationCredentials credentials;
    try {
      credentials =
          integrations
              .credentials(locationId, IntegrationProvider.STRIPE)
              .orElseThrow(StripeClients::notConfigured);
    } catch (IllegalStateException unreadable) {
      LOG.error("The Stripe key saved for location {} cannot be decrypted", locationId, unreadable);
      throw notConfigured();
    }
    StripeClient.StripeClientBuilder builder =
        StripeClient.builder()
            .setApiKey(credentials.secret(SECRET_KEY_FIELD))
            .setConnectTimeout(Math.toIntExact(properties.connectTimeout().toMillis()))
            .setReadTimeout(Math.toIntExact(properties.readTimeout().toMillis()))
            .setMaxNetworkRetries(properties.maxNetworkRetries());
    if (properties.apiBase() != null && !properties.apiBase().isBlank()) {
      builder.setApiBase(properties.apiBase());
    }
    return new StripeAccount(
        builder.build(), credentials.settings().getOrDefault(PUBLISHABLE_KEY_FIELD, ""));
  }

  private static DomainException notConfigured() {
    return new DomainException(
        PaymentErrorCode.PAYMENTS_NOT_CONFIGURED,
        "This location has not set up card payments yet.");
  }

  /**
   * A location's Stripe account.
   *
   * @param client calls Stripe with the location's secret key
   * @param publishableKey the key the location's checkout page uses with Stripe.js, or empty when
   *     none is saved
   */
  public record StripeAccount(StripeClient client, String publishableKey) {}

  /** A location within its tenant, so a cached client never answers for another tenant. */
  private record Key(UUID tenantId, UUID locationId) {}
}
