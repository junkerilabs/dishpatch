package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.StripeClient;
import com.stripe.net.RequestOptions;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Every Stripe call goes through Dishpatch's one platform client to the location's connected
 * account, named in the {@code Stripe-Account} header (KAN-215, ADR 0019). No location secret key
 * is read. A location reads as not set up for card payments until its account exists, and a new
 * payment also needs Stripe to allow charges on it.
 */
@Component
@EnableConfigurationProperties({StripeProperties.class, StripePlatformProperties.class})
public class StripeClients {

  private final StripePlatform platform;
  private final PaymentAccountRepository accounts;
  private final PaymentRepository payments;

  /**
   * Creates the lookup.
   *
   * @param platform the platform's client and publishable key
   * @param accounts the locations' connected accounts in the current tenant
   * @param payments knows which account collected a payment
   */
  public StripeClients(
      StripePlatform platform, PaymentAccountRepository accounts, PaymentRepository payments) {
    this.platform = platform;
    this.accounts = accounts;
    this.payments = payments;
  }

  /**
   * A location's connected account, for calls on payments it already has: reading, cancelling and
   * refunding them, which still work while Stripe has paused new charges.
   *
   * @param locationId the location in the current tenant
   * @return its account
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} when it has no
   *     connected account or the restaurant disconnected it
   */
  public StripeAccount account(UUID locationId) {
    return find(locationId, account -> account.disconnectedAt().isEmpty());
  }

  /**
   * The account that collected a payment, for reading, cancelling and refunding it. It is the
   * location's own, unless the location has another one by now.
   *
   * @param locationId the location in the current tenant
   * @param intentId the PaymentIntent
   * @return the account
   * @throws DomainException as {@link #account}
   */
  public StripeAccount accountOf(UUID locationId, String intentId) {
    return payments
        .findAccountByExternalId(intentId)
        .filter(collectedBy ->
            accounts
                .findByLocationId(locationId)
                .filter(now -> now.getExternalId().equals(collectedBy))
                .isEmpty())
        .map(this::connected)
        .orElseGet(() -> account(locationId));
  }

  /**
   * A location's connected account, for a new payment: Stripe must allow charges on it.
   *
   * @param locationId the location in the current tenant
   * @return its account
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} when it has no
   *     connected account, it is disconnected, or Stripe does not allow charges yet
   */
  public StripeAccount chargingAccount(UUID locationId) {
    return find(locationId, PaymentAccount::canCharge);
  }

  /**
   * A connected account by Stripe's id, for a clean-up that outlives the location's own record.
   *
   * @param accountId Stripe's id, as stored when the account was used
   * @return the account
   */
  public StripeAccount connected(String accountId) {
    return new StripeAccount(platform.client(), accountId, platform.publishableKey());
  }

  private StripeAccount find(UUID locationId, Predicate<PaymentAccount> usable) {
    return accounts
        .findByLocationId(locationId)
        .filter(usable)
        .map(account -> connected(account.getExternalId()))
        .orElseThrow(() ->
            new DomainException(
                PaymentErrorCode.PAYMENTS_NOT_CONFIGURED,
                "This location has not set up card payments yet."));
  }

  /**
   * A location's connected account as Stripe calls need it.
   *
   * @param client the platform's client
   * @param accountId Stripe's id for the connected account, sent as {@code Stripe-Account}
   * @param publishableKey the platform's key, which Stripe.js uses with {@code accountId}
   */
  public record StripeAccount(StripeClient client, String accountId, String publishableKey) {

    /**
     * Options that send a call to this account.
     *
     * @return the options
     */
    public RequestOptions options() {
      return RequestOptions.builder().setStripeAccount(accountId).build();
    }

    /**
     * Options that send a call to this account with an idempotency key.
     *
     * @param idempotencyKey the same for every retry of one call
     * @return the options
     */
    public RequestOptions options(String idempotencyKey) {
      return RequestOptions.builder()
          .setStripeAccount(accountId)
          .setIdempotencyKey(idempotencyKey)
          .build();
    }
  }
}
