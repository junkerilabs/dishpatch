package dev.manish.dishpatch.location.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.platform.BillingState;
import dev.manish.dishpatch.platform.BillingState.State;
import dev.manish.dishpatch.platform.SubscriptionStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BillingStateTest {

  private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");
  private static final UUID PLAN = UUID.randomUUID();

  @Test
  void noRecord_isNone() {
    assertThat(BillingState.none()).isEqualTo(new BillingState(State.NONE, null, null));
  }

  @Test
  void trial_warnsInItsLastThreeDaysAndAfterItEnds() {
    assertThat(state(SubscriptionStatus.TRIALING, null, null).state()).isEqualTo(State.TRIAL);
    assertThat(state(SubscriptionStatus.TRIALING, days(10), null))
        .isEqualTo(new BillingState(State.TRIAL, null, 10));
    assertThat(state(SubscriptionStatus.TRIALING, days(3)).warning())
        .isEqualTo("The free trial ends in 3 days.");
    assertThat(state(SubscriptionStatus.TRIALING, NOW.plus(Duration.ofHours(5))))
        .isEqualTo(new BillingState(State.TRIAL_ENDING, "The free trial ends in 1 day.", 1));
    BillingState expired = state(SubscriptionStatus.TRIALING, days(-2));
    assertThat(expired.state()).isEqualTo(State.TRIAL_EXPIRED);
    assertThat(expired.daysLeft()).isEqualTo(-2);
    assertThat(expired.warning()).contains("trial has ended");
    assertThat(state(SubscriptionStatus.TRIALING, NOW.minus(Duration.ofHours(1))).state())
        .isEqualTo(State.TRIAL_EXPIRED);
  }

  @Test
  void active_isFreeWithoutEndAndDueOncePast() {
    assertThat(state(SubscriptionStatus.ACTIVE, null, null).state()).isEqualTo(State.FREE);
    assertThat(state(SubscriptionStatus.ACTIVE, null, days(30)))
        .isEqualTo(new BillingState(State.ACTIVE, null, 30));
    BillingState due = state(SubscriptionStatus.ACTIVE, null, days(-1));
    assertThat(due.state()).isEqualTo(State.RENEWAL_DUE);
    assertThat(due.warning()).contains("renew");
    BillingState justDue = state(SubscriptionStatus.ACTIVE, null, NOW.minus(Duration.ofHours(1)));
    assertThat(justDue.state()).isEqualTo(State.RENEWAL_DUE);
    assertThat(justDue.daysLeft()).isEqualTo(-1);
  }

  @Test
  void otherStatuses_warn() {
    assertThat(state(SubscriptionStatus.PAST_DUE, null, null).state()).isEqualTo(State.PAST_DUE);
    assertThat(state(SubscriptionStatus.PAUSED, null, null).warning()).contains("paused");
    assertThat(state(SubscriptionStatus.CANCELED, null, null).warning()).contains("canceled");
  }

  @Test
  void subscription_keepsTheCancelTimeUntilReopened() {
    LocationSubscription subscription =
        new LocationSubscription(UUID.randomUUID(), billing(SubscriptionStatus.ACTIVE, " "), NOW);
    assertThat(subscription.getCanceledAt()).isEmpty();
    assertThat(subscription.getBilling().note()).isNull();

    subscription.change(billing(SubscriptionStatus.CANCELED, "left"), NOW);
    subscription.change(billing(SubscriptionStatus.CANCELED, "still"), NOW.plusSeconds(60));
    assertThat(subscription.getCanceledAt()).contains(NOW);

    subscription.change(billing(SubscriptionStatus.ACTIVE, null), NOW.plusSeconds(120));
    assertThat(subscription.getCanceledAt()).isEmpty();
  }

  @Test
  void billing_longNote_isRefused() {
    org.assertj.core.api.Assertions.assertThatIllegalArgumentException()
        .isThrownBy(() -> billing(SubscriptionStatus.ACTIVE, "x".repeat(501)));
  }

  private static LocationSubscription.Billing billing(SubscriptionStatus status, String note) {
    return new LocationSubscription.Billing(PLAN, status, null, null, note);
  }

  private static BillingState state(SubscriptionStatus status, Instant trialEndsAt) {
    return state(status, trialEndsAt, null);
  }

  private static BillingState state(
      SubscriptionStatus status, Instant trialEndsAt, Instant paidThrough) {
    return new LocationSubscription.Billing(PLAN, status, trialEndsAt, paidThrough, null)
        .state(NOW);
  }

  private static Instant days(int days) {
    return NOW.plus(Duration.ofDays(days));
  }
}
