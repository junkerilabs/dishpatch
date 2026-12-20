package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.exception.ApiConnectionException;
import com.stripe.exception.AuthenticationException;
import com.stripe.exception.PermissionException;
import com.stripe.exception.StripeException;
import dev.manish.dishpatch.location.IntegrationConnectionTest;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Tests a location's Stripe secret key by reading its account balance, a call that changes nothing
 * (KAN-145). It uses the same timeouts and network retries as payments, so an outage answers within
 * a bounded time.
 */
@Component
public class StripeConnectionTest implements IntegrationConnectionTest {

  private static final Logger LOG = LoggerFactory.getLogger(StripeConnectionTest.class);

  private final StripeClients clients;

  /**
   * Creates the test.
   *
   * @param clients builds a client for a key
   */
  public StripeConnectionTest(StripeClients clients) {
    this.clients = clients;
  }

  @Override
  public IntegrationProvider provider() {
    return IntegrationProvider.STRIPE;
  }

  @Override
  public ConnectionResult test(IntegrationCredentials credentials) {
    try {
      clients.withKey(credentials.secret(StripeClients.SECRET_KEY)).v1().balance().retrieve();
      return new ConnectionResult(true, "Stripe accepted the secret key.");
    } catch (PermissionException limited) {
      return new ConnectionResult(
          false, "The key is restricted and cannot read the account. Use a key that can.");
    } catch (AuthenticationException refused) {
      return new ConnectionResult(false, "Stripe did not accept the secret key.");
    } catch (ApiConnectionException unreachable) {
      LOG.warn("Stripe could not be reached to test location {}", credentials.locationId());
      return new ConnectionResult(false, "Stripe could not be reached. Try again in a moment.");
    } catch (StripeException failed) {
      LOG.warn(
          "Stripe refused the connection test for location {} with status {}",
          credentials.locationId(),
          failed.getStatusCode());
      return new ConnectionResult(false, "Stripe could not check the key. Try again in a moment.");
    }
  }
}
