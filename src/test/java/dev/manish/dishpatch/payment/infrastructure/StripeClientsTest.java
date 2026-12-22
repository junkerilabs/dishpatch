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
import org.springframework.test.util.ReflectionTestUtils;

class StripeClientsTest {

  private static final String ACCOUNT_ID = ConnectedAccounts.ACCOUNT_ID;

  private final UUID location = UUID.randomUUID();
  private final StripePlatform platform = ConnectedAccounts.platform(null);

  @Test
  void chargingAccount_sendsCallsToTheConnectedAccount_withThePlatformClient() {
    StripeClients clients =
        new StripeClients(
            platform, ConnectedAccounts.holding(ConnectedAccounts.charging(location, ACCOUNT_ID)));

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
            platform, ConnectedAccounts.holding(new PaymentAccount(location, ACCOUNT_ID)));

    assertNotConfigured(() -> clients.chargingAccount(location));
  }

  @Test
  void account_stillReachesAnAccountWithChargesPaused_forExistingPayments() {
    StripeClients clients =
        new StripeClients(
            platform, ConnectedAccounts.holding(new PaymentAccount(location, ACCOUNT_ID)));

    assertThat(clients.account(location).accountId()).isEqualTo(ACCOUNT_ID);
  }

  @Test
  void bothRefuse_disconnectedAccount() {
    PaymentAccount account = ConnectedAccounts.charging(location, ACCOUNT_ID);
    ReflectionTestUtils.setField(account, "disconnectedAt", Instant.now());
    StripeClients clients = new StripeClients(platform, ConnectedAccounts.holding(account));

    assertNotConfigured(() -> clients.account(location));
    assertNotConfigured(() -> clients.chargingAccount(location));
  }

  @Test
  void bothRefuse_locationWithNoConnectedAccount() {
    PaymentAccountRepository none = mock(PaymentAccountRepository.class);
    when(none.findByLocationId(location)).thenReturn(Optional.empty());
    StripeClients clients = new StripeClients(platform, none);

    assertNotConfigured(() -> clients.account(location));
    assertNotConfigured(() -> clients.chargingAccount(location));
  }

  private static void assertNotConfigured(
      org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(PaymentErrorCode.PAYMENTS_NOT_CONFIGURED));
  }
}
