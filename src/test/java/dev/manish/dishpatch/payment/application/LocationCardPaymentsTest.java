package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.CardPayments.CardSetup;
import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.payment.domain.PaymentAccount.AccountStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentAccountRepository;
import dev.manish.dishpatch.payment.infrastructure.StripePlatform;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LocationCardPaymentsTest {

  private static final Instant REPORTED = Instant.parse("2026-12-25T12:00:00Z");

  private final UUID location = UUID.randomUUID();
  private final PaymentAccount account = new PaymentAccount(location, "acct_1");
  private final PaymentAccountRepository accounts = mock(PaymentAccountRepository.class);
  private final StripePlatform platform = mock(StripePlatform.class);
  private final LocationCardPayments cards = new LocationCardPayments(accounts, platform);

  @BeforeEach
  void savedAccount() {
    when(platform.publishableKey()).thenReturn("pk_test_1");
    when(accounts.findByLocationId(location)).thenReturn(Optional.of(account));
  }

  @Test
  void readyAccount_isSetUpWithThePlatformsKeyAndItsOwnId() {
    report(true, REPORTED);

    assertThat(cards.setup(location)).contains(new CardSetup("pk_test_1", "acct_1"));
  }

  @Test
  void accountThatNeverFinishedOnboarding_takesNoCards() {
    assertThat(cards.setup(location)).isEmpty();
  }

  @Test
  void locationWithoutAnAccount_takesNoCards() {
    assertThat(cards.setup(UUID.randomUUID())).isEmpty();
  }

  @Test
  void accountStripeStopsLater_takesNoCards_untilChargesAreBackOn() {
    report(true, REPORTED);
    report(false, REPORTED.plusSeconds(1));
    assertThat(cards.setup(location)).isEmpty();

    report(true, REPORTED.plusSeconds(2));
    assertThat(cards.setup(location)).isPresent();
  }

  @Test
  void disconnectedAccount_takesNoCards() {
    report(true, REPORTED);
    account.disconnect(REPORTED.plusSeconds(1));

    assertThat(cards.setup(location)).isEmpty();
  }

  private void report(boolean chargesEnabled, Instant asOf) {
    account.report(new AccountStatus(chargesEnabled, true, true, List.of()), asOf);
  }
}
