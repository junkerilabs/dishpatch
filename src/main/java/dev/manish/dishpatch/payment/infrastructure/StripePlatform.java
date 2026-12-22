package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.StripeClient;
import com.stripe.net.RequestOptions;
import org.springframework.stereotype.Component;

/**
 * Dishpatch's own Stripe account (KAN-213, ADR 0019): one thread-safe client that reaches every
 * location's connected account through the {@code Stripe-Account} header, with the same timeouts
 * and retries as every other Stripe call.
 */
@Component
public class StripePlatform {

  private final StripeClient client;
  private final String publishableKey;
  private final String connectClientId;
  private final RequestOptions oauthOptions;

  /**
   * Builds the client.
   *
   * @param platform the platform's keys
   * @param properties timeouts, retries and, in tests, where Stripe's API is
   */
  public StripePlatform(StripePlatformProperties platform, StripeProperties properties) {
    StripeClient.StripeClientBuilder builder =
        StripeClient.builder()
            .setApiKey(platform.secretKey())
            .setConnectTimeout(Math.toIntExact(properties.connectTimeout().toMillis()))
            .setReadTimeout(Math.toIntExact(properties.readTimeout().toMillis()))
            .setMaxNetworkRetries(properties.maxNetworkRetries());
    if (properties.apiBase() != null && !properties.apiBase().isBlank()) {
      builder.setApiBase(properties.apiBase());
    }
    this.client = builder.build();
    this.publishableKey = platform.publishableKey();
    this.connectClientId = platform.connectClientId() == null ? "" : platform.connectClientId();
    RequestOptions.RequestOptionsBuilder oauth =
        RequestOptions.builder()
            .setApiKey(platform.secretKey())
            .setConnectTimeout(Math.toIntExact(properties.connectTimeout().toMillis()))
            .setReadTimeout(Math.toIntExact(properties.readTimeout().toMillis()))
            .setMaxNetworkRetries(properties.maxNetworkRetries());
    if (properties.apiBase() != null && !properties.apiBase().isBlank()) {
      // Tests answer OAuth from the same stub as the API.
      oauth.setBaseUrl(properties.apiBase());
    }
    this.oauthOptions = oauth.build();
  }

  /**
   * The platform's client.
   *
   * @return the client
   */
  public StripeClient client() {
    return client;
  }

  /**
   * The platform's Connect client id, which names Dishpatch on Stripe's OAuth page.
   *
   * @return such as {@code ca_123}, or empty when connecting existing accounts is not set up
   */
  public String connectClientId() {
    return connectClientId;
  }

  /**
   * Options for Stripe's OAuth calls, which go to Stripe's Connect host with the platform's key and
   * the same timeouts and retries as every other call.
   *
   * @return the options
   */
  public RequestOptions oauthOptions() {
    return oauthOptions;
  }

  /**
   * The platform's publishable key, which Stripe.js uses with a connected account's id.
   *
   * @return the key
   */
  public String publishableKey() {
    return publishableKey;
  }
}
