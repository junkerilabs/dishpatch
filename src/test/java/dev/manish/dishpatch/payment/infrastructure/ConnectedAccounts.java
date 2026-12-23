package dev.manish.dishpatch.payment.infrastructure;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.payment.domain.PaymentAccount.AccountStatus;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Builds the platform client and a location's connected account for Stripe adapter tests. */
final class ConnectedAccounts {

  static final String PUBLISHABLE_KEY = TestData.secret("pk_test_", 24);
  static final String SECRET_KEY = TestData.secret("sk_test_", 24);
  static final String ACCOUNT_ID = "acct_1Connected";

  private ConnectedAccounts() {}

  /**
   * The platform client, pointed at a stub of Stripe's API.
   *
   * @param apiBase the stub's address, or {@code null} for Stripe itself
   * @return the platform
   */
  static StripePlatform platform(String apiBase) {
    return platformWith(
        new StripeProperties(Duration.ofSeconds(5), Duration.ofSeconds(5), 0, apiBase));
  }

  /**
   * The platform client with its own timeouts and retries.
   *
   * @param properties timeouts, retries and the stub's address
   * @return the platform
   */
  static StripePlatform platformWith(StripeProperties properties) {
    return new StripePlatform(
        new StripePlatformProperties(
            SECRET_KEY,
            PUBLISHABLE_KEY,
            TestData.secret("whsec_", 24),
            TestData.secret("whsec_", 24),
            null),
        properties);
  }

  /**
   * A connected account that Stripe allows to take charges.
   *
   * @param locationId its location
   * @param accountId Stripe's id for it
   * @return the account
   */
  static PaymentAccount charging(UUID locationId, String accountId) {
    PaymentAccount account = new PaymentAccount(locationId, accountId);
    account.report(new AccountStatus(true, true, true, List.of()), Instant.now());
    return account;
  }

  /**
   * A repository that holds one account.
   *
   * @param account the account
   * @return the repository
   */
  static PaymentAccountRepository holding(PaymentAccount account) {
    PaymentAccountRepository accounts = mock(PaymentAccountRepository.class);
    when(accounts.findByLocationId(account.getLocationId())).thenReturn(Optional.of(account));
    return accounts;
  }
}
