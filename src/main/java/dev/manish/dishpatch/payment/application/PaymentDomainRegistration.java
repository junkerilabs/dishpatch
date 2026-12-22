package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.infrastructure.StripePaymentMethodDomains;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.StorefrontHosts;
import org.springframework.stereotype.Service;

/**
 * Registers every storefront host name of the current restaurant on a location's connected account
 * (KAN-232), so Apple Pay and Google Pay show on each. Called when the account is created; a host
 * added later is registered when the account is next connected.
 */
@Service
public class PaymentDomainRegistration {

  private final StorefrontHosts domains;
  private final StripePaymentMethodDomains stripe;

  /**
   * Creates the registration.
   *
   * @param domains the restaurant's storefront host names
   * @param stripe Stripe's payment method domains
   */
  public PaymentDomainRegistration(StorefrontHosts domains, StripePaymentMethodDomains stripe) {
    this.domains = domains;
    this.stripe = stripe;
  }

  /**
   * Registers the current restaurant's host names on an account. Runs outside any transaction,
   * since each host is one call to Stripe.
   *
   * @param accountId Stripe's id for the connected account
   * @return how many hosts Stripe accepted
   */
  public long register(String accountId) {
    return domains.hosts(TenantContext.require()).stream()
        .filter(host -> stripe.register(accountId, host))
        .count();
  }
}
