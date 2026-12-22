package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.payment.PaymentAccountStopped;
import dev.manish.dishpatch.payment.PaymentAccountStopped.Reason;
import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.payment.domain.PaymentAccount.AccountStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentAccountRepository;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

/** Stripe's account events keep the location's account current (KAN-219). */
class PaymentAccountSyncTest {

  private static final Instant NOON = Instant.parse("2026-12-21T12:00:00Z");
  private static final String ACCOUNT = "acct_1";
  private static final AccountStatus ACTIVE = new AccountStatus(true, true, true, List.of());
  private static final AccountStatus PAUSED =
      new AccountStatus(false, false, true, List.of("external_account"));

  private final UUID location = UUID.randomUUID();
  private final PaymentAccount account = new PaymentAccount(location, ACCOUNT);
  private final PaymentAccountRepository accounts = mock(PaymentAccountRepository.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final PaymentAccountSync sync = new PaymentAccountSync(accounts, events);

  @BeforeEach
  void activeAccount() {
    account.report(ACTIVE, NOON);
    when(accounts.findByLocationId(location)).thenReturn(Optional.of(account));
  }

  @Test
  void chargesTurnedOff_stopsTheAccount_auditsIt_andSaysSoOnce() {
    assertThat(sync.report(location, ACCOUNT, PAUSED, NOON.plusSeconds(60))).isTrue();
    assertThat(sync.report(location, ACCOUNT, PAUSED, NOON.plusSeconds(120))).isTrue();

    assertThat(account.canCharge()).isFalse();
    assertThat(account.status()).isEqualTo(PAUSED);
    verify(events)
        .publishEvent(new PaymentAccountStopped(location, ACCOUNT, Reason.CHARGES_DISABLED));
    ArgumentCaptor<Object> published = ArgumentCaptor.forClass(Object.class);
    verify(events, times(2)).publishEvent(published.capture());
    assertThat(published.getAllValues())
        .filteredOn(AuditEvent.class::isInstance)
        .extracting(event -> ((AuditEvent) event).action())
        .containsExactly(PaymentAccountSync.STATUS_CHANGED);
  }

  @Test
  void olderReport_afterNewerOne_changesNothing() {
    sync.report(location, ACCOUNT, PAUSED, NOON.plusSeconds(60));

    sync.report(location, ACCOUNT, ACTIVE, NOON.plusSeconds(30));

    assertThat(account.canCharge()).isFalse();
  }

  @Test
  void chargesTurnedBackOn_letTheLocationChargeAgain_withNoStop() {
    sync.report(location, ACCOUNT, PAUSED, NOON.plusSeconds(60));

    sync.report(location, ACCOUNT, ACTIVE, NOON.plusSeconds(120));

    assertThat(account.canCharge()).isTrue();
    verify(events, times(1)).publishEvent(any(PaymentAccountStopped.class));
  }

  @Test
  void disconnect_stopsTheAccountOnce() {
    assertThat(sync.disconnect(location, ACCOUNT, NOON.plusSeconds(60))).isTrue();
    assertThat(sync.disconnect(location, ACCOUNT, NOON.plusSeconds(61))).isTrue();

    assertThat(account.disconnectedAt()).contains(NOON.plusSeconds(60));
    verify(events).publishEvent(new PaymentAccountStopped(location, ACCOUNT, Reason.DISCONNECTED));
  }

  @Test
  void eventsForAnotherAccount_areNotForThisLocation() {
    assertThat(sync.report(location, "acct_other", PAUSED, NOON.plusSeconds(60))).isFalse();
    assertThat(sync.disconnect(location, "acct_other", NOON.plusSeconds(60))).isFalse();

    assertThat(account.canCharge()).isTrue();
    verify(events, never()).publishEvent(any());
  }
}
