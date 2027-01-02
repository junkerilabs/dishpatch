package dev.manish.dishpatch.payment.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.payment.infrastructure.StripeClients.StripeAccount;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StripeClientsTest {

  private static final String ACCOUNT_ID = ConnectedAccounts.ACCOUNT_ID;

  private final UUID location = UUID.randomUUID();
  private final StripePlatform platform = ConnectedAccounts.platform(null);

  @Test
  void chargingAccount_sendsCallsToTheConnectedAccount_withThePlatformClient() {
    StripeClients clients =
        new StripeClients(
            platform,
            ConnectedAccounts.holding(ConnectedAccounts.charging(location, ACCOUNT_ID)),
            mock(PaymentRepository.class));

    StripeAccount account = clients.chargingAccount(location);

    assertThat(account.client()).isSameAs(platform.client());
    assertThat(account.accountId()).isEqualTo(ACCOUNT_ID);
    assertThat(account.publishableKey()).isEqualTo(ConnectedAccounts.PUBLISHABLE_KEY);
    assertThat(account.options().getStripeAccount()).isEqualTo(ACCOUNT_ID);
    assertThat(account.options("key-1").getStripeAccount()).isEqualTo(ACCOUNT_ID);
    assertThat(account.options("key-1").getIdempotencyKey()).isEqualTo("key-1");
  }

  @Test
  void chargingAccount_refusesAnAccountStripeHasNotEnabledYet() {
    StripeClients clients =
        new StripeClients(
            platform,
            ConnectedAccounts.holding(new PaymentAccount(location, ACCOUNT_ID)),
            mock(PaymentRepository.class));

    assertNotConfigured(() -> clients.chargingAccount(location));
  }

  @Test
  void account_stillReachesAnAccountWithChargesPaused_forExistingPayments() {
    StripeClients clients =
        new StripeClients(
            platform,
            ConnectedAccounts.holding(new PaymentAccount(location, ACCOUNT_ID)),
            mock(PaymentRepository.class));

    assertThat(clients.account(location).accountId()).isEqualTo(ACCOUNT_ID);
  }

  @Test
  void bothRefuse_disconnectedAccount() {
    PaymentAccount account = ConnectedAccounts.charging(location, ACCOUNT_ID);
    // What account.application.deauthorized does to the account.
    account.disconnect(Instant.parse("2027-01-15T12:00:00Z"));
    StripeClients clients =
        new StripeClients(
            platform, ConnectedAccounts.holding(account), mock(PaymentRepository.class));

    assertNotConfigured(() -> clients.account(location));
    assertNotConfigured(() -> clients.chargingAccount(location));
  }

  @Test
  void bothRefuse_locationWithNoConnectedAccount() {
    PaymentAccountRepository none = mock(PaymentAccountRepository.class);
    when(none.findByLocationId(location)).thenReturn(Optional.empty());
    StripeClients clients = new StripeClients(platform, none, mock(PaymentRepository.class));

    assertNotConfigured(() -> clients.account(location));
    assertNotConfigured(() -> clients.chargingAccount(location));
  }

  @Test
  void accountOf_isTheAccountThatCollectedThePayment_evenAfterTheLocationGotAnother() {
    PaymentRepository payments = mock(PaymentRepository.class);
    when(payments.findAccountByExternalId("pi_old")).thenReturn(Optional.of("acct_old"));
    when(payments.findAccountByExternalId("pi_now")).thenReturn(Optional.of(ACCOUNT_ID));
    StripeClients clients =
        new StripeClients(
            platform,
            ConnectedAccounts.holding(ConnectedAccounts.charging(location, ACCOUNT_ID)),
            payments);

    assertThat(clients.accountOf(location, "pi_old").accountId()).isEqualTo("acct_old");
    assertThat(clients.accountOf(location, "pi_now").accountId()).isEqualTo(ACCOUNT_ID);
    assertThat(clients.accountOf(location, "pi_gift").accountId()).isEqualTo(ACCOUNT_ID);
  }

  private static void assertNotConfigured(
      org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(PaymentErrorCode.PAYMENTS_NOT_CONFIGURED));
  }
}
