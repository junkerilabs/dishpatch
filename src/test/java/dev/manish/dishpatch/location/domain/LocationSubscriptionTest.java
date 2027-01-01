package dev.manish.dishpatch.location.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.location.domain.LocationSubscription.Billing;
import dev.manish.dishpatch.platform.SubscriptionStatus;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LocationSubscriptionTest {

  private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

  @ParameterizedTest
  @CsvSource({
    // status, runs with no end, runs before the end, runs from the end on
    "TRIALING, false, false, false",
    "ACTIVE, true, true, false",
    "PAST_DUE, false, true, false",
    "PAUSED, false, false, false",
    "CANCELED, false, true, false",
  })
  void thePaidPeriod_runsOnlyWhilePaidFor(
      SubscriptionStatus status, boolean open, boolean before, boolean over) {
    assertThat(billing(status, null).paidPeriodRuns(NOW)).isEqualTo(open);
    assertThat(billing(status, NOW.plusMillis(1)).paidPeriodRuns(NOW)).isEqualTo(before);
    assertThat(billing(status, NOW).paidPeriodRuns(NOW)).isEqualTo(over);
  }

  @Test
  void aFeeWaiver_endsOnce_untilAnotherStarts() {
    LocationSubscription subscription =
        new LocationSubscription(UUID.randomUUID(), billing(SubscriptionStatus.ACTIVE, null), NOW);
    assertThat(subscription.endFeeWaiver()).isFalse();

    subscription.startFeeWaiver();
    assertThat(subscription.endFeeWaiver()).isTrue();
    assertThat(subscription.endFeeWaiver()).isFalse();

    subscription.startFeeWaiver();
    assertThat(subscription.endFeeWaiver()).isTrue();
  }

  private static Billing billing(SubscriptionStatus status, Instant paidThrough) {
    return new Billing(UUID.randomUUID(), status, null, paidThrough, null);
  }
}
