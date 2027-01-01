package dev.manish.dishpatch.platform.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.manish.dishpatch.platform.BillingState.State;
import dev.manish.dishpatch.platform.SubscriptionStatus;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** When an extra runs, when it stops and what it costs (KAN-412, KAN-427). */
class ExtraSubscriptionTest {

  private static final Instant JAN_31 = Instant.parse("2027-01-31T15:00:00Z");
  private static final Currency USD = Currency.getInstance("USD");

  @Test
  void firstTime_takesThePriceAndSetupFeeOfThatDay_andKeepsThem() {
    ExtraSubscription app = app(change(SubscriptionStatus.ACTIVE), JAN_31);

    app.change(change(SubscriptionStatus.PAUSED), 0, JAN_31.plusSeconds(1));
    app.change(change(SubscriptionStatus.ACTIVE), 0, JAN_31.plusSeconds(2));

    assertThat(app.getBilling().monthlyPrice()).isEqualTo("149.00");
    assertThat(app.getSetupFee()).isEqualTo("199.00");
    assertThat(app.getCurrency()).isEqualTo(USD);
  }

  @Test
  void price_changesOnlyWhenTheOperatorNamesOne() {
    ExtraSubscription app = app(change(SubscriptionStatus.ACTIVE), JAN_31);

    app.change(priced("129"), 0, JAN_31);
    assertThat(app.getBilling().monthlyPrice()).isEqualTo("129.00");
    app.change(change(SubscriptionStatus.PAST_DUE), 0, JAN_31);
    assertThat(app.getBilling().monthlyPrice()).isEqualTo("129.00");
    assertThatIllegalArgumentException().isThrownBy(() -> app.change(priced("-1"), 0, JAN_31));
    assertThatIllegalArgumentException().isThrownBy(() -> app.change(priced("1.005"), 0, JAN_31));
  }

  /** The month that is paid for is counted from the day billing began, whatever the calendar. */
  @ParameterizedTest
  @CsvSource({
    "2027-01-31T15:00:00Z, 2027-02-28T15:00:00Z",
    "2027-02-10T00:00:00Z, 2027-02-28T15:00:00Z",
    "2027-02-28T14:59:59Z, 2027-02-28T15:00:00Z",
    "2027-03-01T00:00:00Z, 2027-03-31T15:00:00Z",
    "2027-06-30T16:00:00Z, 2027-07-31T15:00:00Z",
  })
  void canceledMidMonth_runsToTheEndOfThePaidMonth(Instant canceled, Instant stops) {
    ExtraSubscription app = app(change(SubscriptionStatus.ACTIVE), JAN_31);

    app.change(change(SubscriptionStatus.CANCELED), 0, canceled);

    assertThat(app.getBilling().paidThrough()).isEqualTo(stops);
    assertThat(app.getCanceledAt()).contains(canceled);
    assertThat(app.runs(canceled)).isTrue();
    assertThat(app.runs(stops.minusSeconds(1))).isTrue();
    assertThat(app.runs(stops)).isFalse();
    assertThat(app.state(canceled).warning())
        .isEqualTo("The customer app is canceled and stops when the paid period ends.");
    assertThat(app.state(stops).warning()).isEqualTo("The customer app has been canceled.");

    // Saving it again, such as to add a note, never moves the day.
    app.change(change(SubscriptionStatus.CANCELED), 0, stops.plus(Duration.ofDays(40)));
    assertThat(app.getBilling().paidThrough()).isEqualTo(stops);
    assertThat(app.getCanceledAt()).contains(canceled);
  }

  @Test
  void canceled_stopsOnTheDayOnRecord_orTheOneTheOperatorNames() {
    ExtraSubscription app = app(paidThrough(SubscriptionStatus.ACTIVE, days(10)), JAN_31);
    app.change(change(SubscriptionStatus.CANCELED), 0, days(1));
    assertThat(app.getBilling().paidThrough()).isEqualTo(days(10));

    app.change(paidThrough(SubscriptionStatus.CANCELED, days(2)), 0, days(2));
    assertThat(app.runs(days(2))).isFalse();
  }

  @Test
  void canceled_stopsAtOnce_whenNothingWasPaidFor() {
    ExtraSubscription free = till("0");
    free.change(change(SubscriptionStatus.CANCELED), 0, days(1));
    assertThat(free.runs(days(1))).isFalse();

    ExtraSubscription trial = app(change(SubscriptionStatus.TRIALING), JAN_31);
    trial.change(change(SubscriptionStatus.CANCELED), 0, days(1));
    assertThat(trial.runs(days(1))).isFalse();

    ExtraSubscription paused = app(change(SubscriptionStatus.ACTIVE), JAN_31);
    paused.change(change(SubscriptionStatus.PAUSED), 0, days(1));
    assertThat(paused.runs(days(1))).isFalse();
    paused.change(change(SubscriptionStatus.CANCELED), 0, days(2));
    assertThat(paused.runs(days(2))).isFalse();
  }

  @Test
  void overduePayment_onlyWarns() {
    ExtraSubscription till = till("30");
    till.change(change(SubscriptionStatus.PAST_DUE), 0, days(1));

    assertThat(till.runs(days(100))).isTrue();
    assertThat(till.state(days(100)).state()).isEqualTo(State.PAST_DUE);
    assertThat(till.state(days(100)).warning()).contains("till is overdue");

    till.change(paidThrough(SubscriptionStatus.ACTIVE, days(3)), 0, days(1));
    assertThat(till.runs(days(100))).isTrue();
    assertThat(till.state(days(100)).state()).isEqualTo(State.RENEWAL_DUE);
  }

  @Test
  void trial_endsByItself_afterTheOffersDays_andSavingAgainNeverLengthensIt() {
    ExtraSubscription till =
        new ExtraSubscription(
            Extra.TILL,
            UUID.randomUUID(),
            new ExtraOffer.Terms(BigDecimal.TEN, BigDecimal.ZERO, USD, 14),
            change(SubscriptionStatus.TRIALING),
            JAN_31);
    till.change(change(SubscriptionStatus.TRIALING), 14, days(5));

    assertThat(till.getBilling().trialEndsAt()).isEqualTo(days(14));
    assertThat(till.runs(days(13))).isTrue();
    assertThat(till.runs(days(14))).isFalse();
    assertThat(till.state(days(20)).state()).isEqualTo(State.TRIAL_EXPIRED);
    assertThat(app(change(SubscriptionStatus.TRIALING), JAN_31).runs(days(1000))).isTrue();
  }

  @Test
  void whatWasNeverOn_cannotBeStopped_andBelongsWhereItBelongs() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> app(change(SubscriptionStatus.PAUSED), JAN_31));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> app(change(SubscriptionStatus.CANCELED), JAN_31));
    assertThatIllegalArgumentException()
        .isThrownBy(() ->
            new ExtraSubscription(
                Extra.TILL, null, offer("1"), change(SubscriptionStatus.ACTIVE), JAN_31));
  }

  @Test
  void note_isKeptShort() {
    assertThat(noted("  ").note()).isNull();
    assertThat(noted(" Paid by card ").note()).isEqualTo("Paid by card");
    assertThatIllegalArgumentException().isThrownBy(() -> noted("x".repeat(501)));
  }

  @Test
  void offer_refusesWhatNoCurrencyOrTrialAllows() {
    assertThatIllegalArgumentException().isThrownBy(() -> offer("-1"));
    assertThatIllegalArgumentException().isThrownBy(() -> offer("0.001"));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new ExtraOffer.Terms(BigDecimal.ONE, BigDecimal.ONE, USD, 366));
  }

  private static ExtraSubscription app(ExtraSubscription.Change change, Instant now) {
    return new ExtraSubscription(Extra.CUSTOMER_APP, null, offer("149"), change, now);
  }

  private static ExtraSubscription till(String price) {
    return new ExtraSubscription(
        Extra.TILL, UUID.randomUUID(), offer(price), change(SubscriptionStatus.ACTIVE), JAN_31);
  }

  private static ExtraOffer.Terms offer(String price) {
    return new ExtraOffer.Terms(new BigDecimal(price), new BigDecimal("199"), USD, 0);
  }

  private static ExtraSubscription.Change change(SubscriptionStatus status) {
    return paidThrough(status, null);
  }

  private static ExtraSubscription.Change paidThrough(SubscriptionStatus status, Instant through) {
    return new ExtraSubscription.Change(status, null, through, null, null);
  }

  private static ExtraSubscription.Change priced(String price) {
    return new ExtraSubscription.Change(
        SubscriptionStatus.ACTIVE, null, null, new BigDecimal(price), null);
  }

  private static ExtraSubscription.Change noted(String note) {
    return new ExtraSubscription.Change(SubscriptionStatus.ACTIVE, null, null, null, note);
  }

  private static Instant days(int days) {
    return JAN_31.plus(Duration.ofDays(days));
  }
}
