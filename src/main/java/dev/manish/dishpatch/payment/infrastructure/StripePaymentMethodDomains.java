package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.exception.StripeException;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentMethodDomainCreateParams;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Registers a storefront's host name as a payment method domain on a connected account (KAN-232),
 * so Apple Pay and Google Pay show at checkout. With direct charges the domain belongs to the
 * connected account, so the call names it in the {@code Stripe-Account} header.
 */
@Component
public class StripePaymentMethodDomains {

  private static final Logger LOG = LoggerFactory.getLogger(StripePaymentMethodDomains.class);

  private final StripePlatform platform;

  /**
   * Creates the adapter.
   *
   * @param platform the platform's client
   */
  public StripePaymentMethodDomains(StripePlatform platform) {
    this.platform = platform;
  }

  /**
   * Registers a host name on an account. Card payments work without it, so a failure is logged and
   * not raised; registering again later is safe.
   *
   * @param accountId Stripe's id for the connected account
   * @param host the storefront's host name
   * @return whether Stripe accepted it
   */
  public boolean register(String accountId, String host) {
    try {
      platform
          .client()
          .v1()
          .paymentMethodDomains()
          .create(
              PaymentMethodDomainCreateParams.builder().setDomainName(host).build(),
              RequestOptions.builder()
                  .setStripeAccount(accountId)
                  .setIdempotencyKey("account-%s-domain-%s".formatted(accountId, host))
                  .build());
      return true;
    } catch (StripeException e) {
      LOG.warn(
          "Stripe did not register {} on account {} (request {}, code {})",
          host,
          accountId,
          e.getRequestId(),
          e.getCode(),
          e);
      return false;
    }
  }
}
