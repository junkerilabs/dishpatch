package dev.manish.dishpatch.delivery.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.order.DeliveryStatus;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class DeliveryTest {

  private static final Instant SOON = Instant.parse("2026-12-26T18:32:00Z");

  private final Delivery delivery =
      new Delivery(UUID.randomUUID(), UUID.randomUUID(), Money.of("4.99", "USD"));

  @Test
  void follow_takesOverWhatIsNew_andKeepsWhatTheReportLeavesOut() {
    delivery.follow(report(DeliveryStatus.WAITING_FOR_DRIVER, "https://track.example/1", SOON));
    delivery.follow(report(DeliveryStatus.PICKED_UP, null, null));
    delivery.follow(report(DeliveryStatus.DRIVER_ASSIGNED, null, SOON.plusSeconds(60)));

    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.PICKED_UP);
    assertThat(delivery.getTrackingUrl()).contains("https://track.example/1");
    assertThat(delivery.getPickupAt()).contains(SOON.plusSeconds(60));
    assertThat(delivery.getProblem()).isEmpty();
  }

  @Test
  void removeTracking_takesTheLinkAndTheExplanationOnly() {
    delivery.follow(report(DeliveryStatus.DELIVERED, "https://track.example/1", SOON));
    delivery.notice("DoorDash refused this delivery: dropoff_address: 1 Main St is unknown");

    delivery.removeTracking();

    assertThat(delivery.getTrackingUrl()).isEmpty();
    assertThat(delivery.getProblem()).isEmpty();
    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.DELIVERED);
    assertThat(delivery.getPickupAt()).contains(SOON);
  }

  @Test
  void follow_aStatusDoorDashAddsLater_stillShowsTheDeliveryIsBooked() {
    delivery.follow(report(null, null, null));

    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.WAITING_FOR_DRIVER);
  }

  @Test
  void follow_aCancellationByDoorDash_tellsStaffWhy() {
    delivery.follow(
        new DeliveryReport(
            Optional.of(DeliveryStatus.CANCELLED),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.of("no_available_dashers")));

    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.CANCELLED);
    assertThat(delivery.getProblem().orElseThrow()).contains("no_available_dashers");
  }

  @Test
  void fail_onlyBeforeItIsBooked_andTheBookingFoundLaterClearsIt() {
    delivery.fail("x".repeat(Delivery.MAX_PROBLEM_LENGTH + 1));
    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.FAILED);
    assertThat(delivery.getProblem().orElseThrow()).hasSize(Delivery.MAX_PROBLEM_LENGTH);

    delivery.follow(report(DeliveryStatus.DRIVER_ASSIGNED, null, null));
    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.DRIVER_ASSIGNED);
    assertThat(delivery.getProblem()).isEmpty();

    delivery.fail("Too late to fail");
    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.DRIVER_ASSIGNED);
  }

  @Test
  void follow_keepsWhatDoorDashChargesAndPassesOn_untilItSaysOtherwise() {
    assertThat(delivery.getFee()).isEmpty();
    assertThat(delivery.getTip()).isEmpty();

    delivery.follow(report(DeliveryStatus.WAITING_FOR_DRIVER, null, null));
    assertThat(delivery.getFee()).contains(Money.of("9.75", "USD"));
    assertThat(delivery.getTip()).contains(Money.of("3.00", "USD"));

    delivery.follow(costing(DeliveryStatus.DELIVERED, 1180L, null));
    assertThat(delivery.getFee()).contains(Money.of("11.80", "USD"));
    assertThat(delivery.getTip()).contains(Money.of("3.00", "USD"));
  }

  @Test
  void costWarning_saysWhenTheFeePassesTheGuestsByMoreThanTheMargin_whileUnderWay() {
    assertThat(delivery.costWarning(BigDecimal.ZERO)).isEmpty();

    delivery.follow(costing(DeliveryStatus.WAITING_FOR_DRIVER, 999L, 300L));
    assertThat(delivery.costWarning(new BigDecimal("5.00"))).isEmpty();
    delivery.follow(costing(DeliveryStatus.DRIVER_ASSIGNED, 1000L, 300L));
    assertThat(delivery.costWarning(new BigDecimal("5.00")))
        .contains("DoorDash charges 10.00 USD for this delivery, and the guest paid 4.99 for it.");

    delivery.follow(costing(DeliveryStatus.DELIVERED, 1000L, 300L));
    assertThat(delivery.costWarning(new BigDecimal("5.00"))).isEmpty();
  }

  @Test
  void deliveryBookedBeforeAmountsWereKept_isStillFollowed() {
    ReflectionTestUtils.setField(delivery, "currency", null);
    ReflectionTestUtils.setField(delivery, "guestFee", null);

    delivery.follow(costing(DeliveryStatus.PICKED_UP, 2000L, 300L));

    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.PICKED_UP);
    assertThat(delivery.getFee()).isEmpty();
    assertThat(delivery.costWarning(BigDecimal.ZERO)).isEmpty();
  }

  @Test
  void callOff_endsIt_unlessItArrived() {
    delivery.notice("Trying again");
    delivery.callOff();
    assertThat(delivery.getStatus()).isEqualTo(DeliveryStatus.CANCELLED);
    assertThat(delivery.getProblem()).isEmpty();

    Delivery arrived = new Delivery(UUID.randomUUID(), UUID.randomUUID(), Money.of("4.99", "USD"));
    arrived.follow(report(DeliveryStatus.DELIVERED, null, null));
    arrived.callOff();
    assertThat(arrived.getStatus()).isEqualTo(DeliveryStatus.DELIVERED);
  }

  private static DeliveryReport costing(DeliveryStatus status, Long fee, Long tip) {
    return new DeliveryReport(
        Optional.of(status),
        Optional.ofNullable(fee),
        Optional.ofNullable(tip),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty());
  }

  private static DeliveryReport report(DeliveryStatus status, String trackingUrl, Instant pickup) {
    return new DeliveryReport(
        Optional.ofNullable(status),
        Optional.of(975L),
        Optional.of(300L),
        Optional.ofNullable(trackingUrl),
        Optional.of("1343593362"),
        Optional.ofNullable(pickup),
        Optional.empty(),
        Optional.empty());
  }
}
