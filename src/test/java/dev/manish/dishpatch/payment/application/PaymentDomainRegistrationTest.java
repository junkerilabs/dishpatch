package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.payment.infrastructure.PaymentAccountRepository;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentMethodDomains;
import dev.manish.dishpatch.payment.infrastructure.StripeWallets;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.StorefrontHosts;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Every storefront host of the restaurant is registered on its account (KAN-232). */
class PaymentDomainRegistrationTest {

  private final StorefrontHosts domains = mock(StorefrontHosts.class);
  private final PaymentAccountRepository accounts = mock(PaymentAccountRepository.class);
  private final StripePaymentMethodDomains stripe = mock(StripePaymentMethodDomains.class);
  private final StripeWallets wallets = mock(StripeWallets.class);
  private final PaymentDomainRegistration registration =
      new PaymentDomainRegistration(domains, accounts, stripe, wallets);

  @Test
  void registersEachHost_andCountsTheOnesStripeAccepted() {
    UUID tenant = UUID.randomUUID();
    when(domains.hosts(tenant)).thenReturn(List.of("order.pasta.example", "pasta.example"));
    when(stripe.register("acct_1", "order.pasta.example")).thenReturn(true);
    when(stripe.register("acct_1", "pasta.example")).thenReturn(false);

    try (TenantContext.Scope scope = TenantContext.open(tenant)) {
      assertThat(registration.register("acct_1")).isOne();
    }

    verify(stripe).register("acct_1", "order.pasta.example");
    verify(stripe).register("acct_1", "pasta.example");
    verify(wallets).turnOn("acct_1");
  }

  @Test
  void registerMissing_asksOnlyForTheHostsAnAccountDoesNotHave() {
    UUID tenant = UUID.randomUUID();
    when(accounts.findByDisconnectedAtIsNull())
        .thenReturn(List.of(account("acct_1"), account("acct_2")));
    when(domains.hosts(tenant)).thenReturn(List.of("new.example", "pasta.example"));
    when(stripe.registered("acct_1")).thenReturn(Optional.of(Set.of("pasta.example")));
    when(stripe.registered("acct_2"))
        .thenReturn(Optional.of(Set.of("new.example", "pasta.example")));
    when(stripe.register("acct_1", "new.example")).thenReturn(true);

    try (TenantContext.Scope scope = TenantContext.open(tenant)) {
      assertThat(registration.registerMissing()).isOne();
    }

    verify(stripe, times(1)).register(any(), any());
    verify(wallets).turnOn("acct_1");
    verify(wallets).turnOn("acct_2");
  }

  @Test
  void registerMissing_leavesAnAccountStripeCannotRead_andGoesOnToTheNext() {
    UUID tenant = UUID.randomUUID();
    when(accounts.findByDisconnectedAtIsNull())
        .thenReturn(List.of(account("acct_1"), account("acct_2")));
    when(domains.hosts(tenant)).thenReturn(List.of("pasta.example"));
    when(stripe.registered("acct_1")).thenReturn(Optional.empty());
    when(stripe.registered("acct_2")).thenReturn(Optional.of(Set.of()));
    when(stripe.register("acct_2", "pasta.example")).thenReturn(true);

    try (TenantContext.Scope scope = TenantContext.open(tenant)) {
      assertThat(registration.registerMissing()).isOne();
    }

    verify(stripe, never()).register(eq("acct_1"), any());
  }

  @Test
  void registerMissing_withoutAnAccount_asksStripeNothing() {
    when(accounts.findByDisconnectedAtIsNull()).thenReturn(List.of());

    assertThat(registration.registerMissing()).isZero();

    verifyNoInteractions(stripe, wallets);
  }

  private static PaymentAccount account(String accountId) {
    return new PaymentAccount(UUID.randomUUID(), accountId);
  }
}
