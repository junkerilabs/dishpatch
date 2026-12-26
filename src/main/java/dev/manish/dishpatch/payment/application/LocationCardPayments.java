package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.location.CardPayments;
import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.payment.infrastructure.PaymentAccountRepository;
import dev.manish.dishpatch.payment.infrastructure.StripePlatform;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Answers whether a location can take cards on its connected Stripe account, and with which public
 * values the customer's browser collects them (KAN-219, KAN-338).
 */
@Service
public class LocationCardPayments implements CardPayments {

  private final PaymentAccountRepository accounts;
  private final StripePlatform platform;

  /**
   * Creates the lookup.
   *
   * @param accounts the locations' connected accounts in the current tenant
   * @param platform the platform's publishable key
   */
  LocationCardPayments(PaymentAccountRepository accounts, StripePlatform platform) {
    this.accounts = accounts;
    this.platform = platform;
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<CardSetup> setup(UUID locationId) {
    return accounts
        .findByLocationId(locationId)
        .filter(PaymentAccount::canCharge)
        .map(account -> new CardSetup(platform.publishableKey(), account.getExternalId()));
  }
}
