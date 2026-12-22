package dev.manish.dishpatch.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.payment.domain.PaymentAccount.AccountStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A connected account keeps Stripe's newest report and nothing older (KAN-214). */
class PaymentAccountTest {

  private static final Instant NOON = Instant.parse("2026-12-21T12:00:00Z");
  private static final AccountStatus ONBOARDING =
      new AccountStatus(false, false, false, List.of("business_profile.url"));
  private static final AccountStatus ACTIVE = new AccountStatus(true, true, true, List.of());

  private final PaymentAccount account = new PaymentAccount(UUID.randomUUID(), "acct_1");

  @Test
  void newAccount_cannotCharge_untilStripeSaysSo() {
    assertThat(account.canCharge()).isFalse();
    assertThat(account.statusAsOf()).isEmpty();
    assertThat(account.status()).isEqualTo(new AccountStatus(false, false, false, List.of()));
  }

  @Test
  void report_copiesStripesStatus() {
    assertThat(account.report(ACTIVE, NOON)).isTrue();

    assertThat(account.status()).isEqualTo(ACTIVE);
    assertThat(account.canCharge()).isTrue();
    assertThat(account.statusAsOf()).contains(NOON);
  }

  @Test
  void report_olderOrSameTime_isIgnored() {
    account.report(ACTIVE, NOON);

    assertThat(account.report(ONBOARDING, NOON.minusSeconds(1))).isFalse();
    assertThat(account.report(ONBOARDING, NOON)).isFalse();
    assertThat(account.status()).isEqualTo(ACTIVE);
  }

  @Test
  void report_newerButUnchanged_movesTheTimeOnly() {
    account.report(ONBOARDING, NOON);

    assertThat(account.report(ONBOARDING, NOON.plusSeconds(60))).isFalse();
    assertThat(account.statusAsOf()).contains(NOON.plusSeconds(60));
  }

  @Test
  void disconnect_stopsCharges_once_andNoLaterReportReconnects() {
    account.report(ACTIVE, NOON);

    assertThat(account.disconnect(NOON.plusSeconds(1))).isTrue();
    assertThat(account.disconnect(NOON.plusSeconds(2))).isFalse();
    account.report(ACTIVE, NOON.plusSeconds(3));

    assertThat(account.canCharge()).isFalse();
    assertThat(account.disconnectedAt()).contains(NOON.plusSeconds(1));
  }
}
