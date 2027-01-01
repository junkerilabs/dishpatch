package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.payment.infrastructure.PaymentAccountRepository;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentMethodDomains;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.StorefrontHosts;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * Registers every storefront host name of the current restaurant on a location's connected account
 * (KAN-232), so Apple Pay and Google Pay show on each. Called when the account is created; {@link
 * PaymentDomainJob} registers the hosts added later.
 */
@Service
public class PaymentDomainRegistration {

  private final StorefrontHosts domains;
  private final PaymentAccountRepository accounts;
  private final StripePaymentMethodDomains stripe;

  /**
   * Creates the registration.
   *
   * @param domains the restaurant's storefront host names
   * @param accounts the locations' connected accounts in the current tenant
   * @param stripe Stripe's payment method domains
   */
  public PaymentDomainRegistration(
      StorefrontHosts domains,
      PaymentAccountRepository accounts,
      StripePaymentMethodDomains stripe) {
    this.domains = domains;
    this.accounts = accounts;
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

  /**
   * Registers the current restaurant's host names that its connected accounts do not have yet. Runs
   * outside any transaction, since it asks Stripe what each account has. An account that Stripe
   * cannot read now is left for the next run.
   *
   * @return how many hosts Stripe accepted, counted once per account
   */
  public long registerMissing() {
    Set<String> accountIds =
        accounts.findByDisconnectedAtIsNull().stream()
            .map(PaymentAccount::getExternalId)
            .collect(Collectors.toSet());
    if (accountIds.isEmpty()) {
      return 0;
    }
    List<String> hosts = domains.hosts(TenantContext.require());
    if (hosts.isEmpty()) {
      return 0;
    }
    return accountIds.stream().mapToLong(accountId -> registerMissing(accountId, hosts)).sum();
  }

  private long registerMissing(String accountId, List<String> hosts) {
    return stripe
        .registered(accountId)
        .map(known ->
            hosts.stream()
                .filter(host -> !known.contains(host))
                .filter(host -> stripe.register(accountId, host))
                .count())
        .orElse(0L);
  }
}
